package build.raft.app

import androidx.compose.ui.unit.Dp
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.artifactCanonicalId
import build.raft.app.data.artifactIdOrNull
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.artifactWebUrl
import build.raft.app.data.isArtifactContentHost
import build.raft.app.model.MemberKind
import build.raft.app.settings.SETTINGS_WEBVIEW_REFRESH_LEAD_MS
import build.raft.app.settings.SettingsWebViewTokenClock
import build.raft.app.settings.raftAuthenticatedOwnWebPageUrlOrNull
import build.raft.app.settings.raftUrlIsAppStoreRestrictedPurchaseUrl
import build.raft.app.shell.RaftOwnLinkRoute
import build.raft.app.shell.RaftOwnLinkWebPageReason
import build.raft.app.shell.raftOwnLinkRoute
import build.raft.app.thread.isRaftLinkIdentifier
import build.raft.app.thread.key
import build.raft.app.thread.parseRaftMessageLink
import build.raft.app.thread.raftLinkPercentDecodeOrNull
import build.raft.app.thread.raftOwnWebLinkPath
import build.raft.webcontainer.WebContainerAndroidInsetMode
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import kotlin.math.roundToInt
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The in-app Artifact viewer: a native page whose header is painted from the opener's card at
 * once, over the web viewer's own page (`<web>/artifacts/<id>[/v/<n>]`, the canonical link's page
 * "phones open in a web view") in a signed-in WebView. The web page keeps every check it has (the
 * frame ticket from its viewer answer, Porthole's sandbox, the content-domain pin). It is opened
 * with the embed contract ([raftArtifactViewerEmbeddedUrl]), so the page draws no title bar of its own
 * under the native one (Back and the title) but keeps its toolbar and full ⋯ menu, and an address
 * that leaves the Artifact closes the viewer
 * ([raftArtifactViewerNavigation]): its original message opens natively.
 *
 * Tenny's WebView rules, all enforced here and in the platform hosts:
 * 1. The session (`slock_access_token` in localStorage) is written only into a top-level document
 *    of the configured web origin: the platform script is scoped to that origin and top-level
 *    frames, and the script itself returns unless `window.top === window` and `location.origin`
 *    is the web origin ([raftArtifactViewerGuardedScript]). Never the content domain.
 * 2. Every top-level document stays on the web origin ([RaftWebViewConfig.mainFrameOrigin]); a
 *    top-level navigation anywhere else is blocked and opened in the system browser
 *    ([raftArtifactViewerBlockedNavigationTarget]). Sub-frames (the content frame) load freely.
 * 3. No native bridge: host events stay off (no message listener, no JS interface), so neither the
 *    page nor the content frame can call into the app.
 *
 * Tenny's cache rules ([RaftArtifactViewerCache]): per web origin + account + server, cleared on
 * sign-out or a switch, nothing reused for an unknown subject; a 403/404 replaces the screen and
 * drops the cached copy; a frame ticket is never held by the app at all.
 */
/** Account-level subject shared across every server in the same environment/account. */
internal data class RaftArtifactViewerAccountSubject(
    val webOrigin: String,
    val environmentId: String,
    val accountId: String,
)

internal const val RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX = "|win=standalone"

internal data class RaftArtifactViewerScope(
    /** `https://host[:port]` of the environment's web app. */
    val webOrigin: String,
    val environmentId: String,
    val accountId: String,
    val serverId: String,
) {
    val accountSubject: RaftArtifactViewerAccountSubject
        get() = RaftArtifactViewerAccountSubject(webOrigin, environmentId, accountId)

    /**
     * Server-wide keep-alive key: used by the legacy single-slot `RaftSandboxWebView` host
     * (`mobile_web_container_v1=false`) and as the shared prewarm slot (`raft-app-warm`) before a
     * concrete Artifact claims it. A kept document is never shown under another scope.
     */
    val keepAliveKey: String get() = "artifact-viewer|$webOrigin|$environmentId|$accountId|$serverId"

    /** Prefix shared by every per-artifact keep-alive slot belonging to this scope. */
    val artifactKeepAlivePrefix: String get() = "$keepAliveKey|artifact="

    /**
     * Per-artifact keep-alive slot key for `compose/web-container`'s multi-slot LRU pool
     * (`#wg-mobile-feedback:#335`): isolates parked WebViews by scope, Artifact (`target.key`:
     * canonical ID + optional pinned version), the boot-latched embed context
     * (`hostConversation`, `hostHead`, `lang`), and standalone-window isolation
     * (`|win=standalone`, `#proj-mobile:#742`) so standalone windows never collide with or steal
     * main-window column WebViews.
     */
    fun artifactKeepAliveKey(
        target: ArtifactLinkTarget,
        conversationId: String? = null,
        hostHead: Int? = null,
        langTag: String? = null,
        standaloneWindow: Boolean = false,
    ): String {
        val conv = raftArtifactViewerHostConversationOrNull(conversationId).orEmpty()
        val head = raftArtifactViewerHostHeadOrNull(hostHead)?.toString().orEmpty()
        val lang = raftEmbeddedWebLangOrNull(langTag).orEmpty()
        val windowSuffix = if (standaloneWindow) RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX else ""
        return "$artifactKeepAlivePrefix${target.key}|conv=$conv|head=$head|lang=$lang$windowSuffix"
    }

    companion object {
        /** Null (no reuse, no cache) when any part of the subject is unknown. */
        fun of(webBaseUrl: String?, owner: AuthenticatedRouteOwner?): RaftArtifactViewerScope? {
            val origin = webBaseUrl?.let(::raftWebOriginOf) ?: return null
            val o = owner ?: return null
            if (o.environmentId.isBlank() || o.accountId.isBlank() || o.serverId.isBlank()) return null
            return RaftArtifactViewerScope(origin, o.environmentId.trim(), o.accountId.trim(), o.serverId.trim())
        }
    }
}

/** What the native header shows: an opener's card, or the last one seen in this scope. Never a ticket or URL. */
internal data class RaftArtifactViewerHeader(
    val id: String,
    val title: String,
    val kind: ArtifactKind,
    /** The version the viewer opens (the pinned one, else the latest known). */
    val version: Int?,
) {
    companion object {
        fun of(summary: ArtifactSummary, target: ArtifactLinkTarget): RaftArtifactViewerHeader =
            RaftArtifactViewerHeader(
                id = summary.id,
                title = summary.title,
                kind = summary.kind,
                version = target.version ?: summary.latestVersion.takeIf { it > 0 } ?: summary.version.takeIf { it > 0 },
            )
    }
}

/**
 * The viewer's memory across opens: last headers, and per-slot metadata for kept WebView documents
 * (both legacy single-slot `scope.keepAliveKey` and multi-slot `scope.artifactKeepAliveKey(...)`).
 *
 * Scoped by `(webOrigin, environmentId, accountId)` with per-server isolation (`#proj-mobile:#742`):
 * switching servers within the same account preserves each server's cached headers and parked
 * WebViews (so switching servers in the main window never evicts an open iPad Artifact window on
 * another server), while switching account/environment/origin or signing out clears everything.
 * A null scope (unknown subject) reads and writes nothing.
 */
internal class RaftArtifactViewerCache(
    private val maxEntries: Int = 64,
    /** Every kept document must be dropped (another account/origin/environment, sign-out). */
    private val onKeptDocumentDropped: () -> Unit = {},
    /** One specific kept slot must be dropped (403/404, load error, stale slot). */
    private val onKeptSlotDropped: (String) -> Unit = { onKeptDocumentDropped() },
) {
    private data class KeptSlotState(
        val serverId: String,
        val document: RaftArtifactKeptDocument? = null,
        /** [raftArtifactViewerSessionMark] of the access token this slot was booted/synced with. */
        val sessionMark: Int? = null,
        /** Latched `hostConversation` (`embed.ts` reads once per document). */
        val conversation: String? = null,
        /** Latched `hostHead` (`embed.ts` reads once per document). */
        val hostHead: Int? = null,
        /** App UI language (`lang` param) this slot was booted with. */
        val langTag: String? = null,
        /** True once a viewer showing a real Artifact (not just `raft-app-warm`) was parked from this slot. */
        val renderedArtifact: Boolean = false,
        /** True for a standalone iPad Artifact window slot (`|win=standalone`). */
        val standaloneWindow: Boolean = false,
    )

    private var accountSubject: RaftArtifactViewerAccountSubject? = null
    private val headers = LinkedHashMap<Pair<String, String>, RaftArtifactViewerHeader>()
    private val keptSlots = LinkedHashMap<String, KeptSlotState>()

    fun header(scope: RaftArtifactViewerScope?, id: String): RaftArtifactViewerHeader? =
        if (!matchesAccount(scope)) null else headers[scope!!.serverId to id]

    fun remember(scope: RaftArtifactViewerScope?, header: RaftArtifactViewerHeader) {
        if (scope == null || header.id.isBlank()) return
        adopt(scope)
        val key = scope.serverId to header.id
        headers.remove(key)
        headers[key] = header
        while (headers.size > maxEntries) headers.remove(headers.keys.first())
    }

    /**
     * Records that the kept WebView under [slotKey] now shows [target] at [documentUrl]. Refused
     * (and that slot dropped) unless the URL is a top-level page of the scope's own web origin:
     * never the content domain, never anything carrying a frame ticket.
     */
    fun rememberKeptDocument(
        scope: RaftArtifactViewerScope?,
        target: ArtifactLinkTarget,
        documentUrl: String,
        accessToken: String,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
        renderedArtifact: Boolean? = null,
    ): Boolean {
        if (scope == null || slotKey.isBlank()) return false
        adopt(scope)
        if (!raftArtifactViewerDocumentUrlIsKeepable(scope.webOrigin, documentUrl)) {
            dropKeptSlot(slotKey)
            return false
        }
        val existing = keptSlots.remove(slotKey)?.takeIf { it.serverId == scope.serverId }
        keptSlots[slotKey] =
            (existing ?: KeptSlotState(
                serverId = scope.serverId,
                standaloneWindow = slotKey.endsWith(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX),
            )).copy(
                document = RaftArtifactKeptDocument(target, documentUrl),
                sessionMark = raftArtifactViewerSessionMark(accessToken),
                renderedArtifact = renderedArtifact ?: existing?.renderedArtifact ?: false,
                standaloneWindow = existing?.standaloneWindow == true || slotKey.endsWith(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX),
            )
        trimKeptSlots()
        return true
    }

    /**
     * A WebView was prewarmed for [scope] on the viewer's route with no Artifact, signed in with
     * [accessToken], for the conversation on screen ([conversationId]), the head height ([hostHead]),
     * and the App's UI language ([langTag]), all latched from its first address.
     */
    fun markKeptWarm(
        scope: RaftArtifactViewerScope?,
        accessToken: String,
        conversationId: String? = null,
        hostHead: Int? = null,
        langTag: String? = null,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ) {
        if (scope == null || slotKey.isBlank()) return
        adopt(scope)
        keptSlots.remove(slotKey)
        keptSlots[slotKey] =
            KeptSlotState(
                serverId = scope.serverId,
                document = null,
                sessionMark = raftArtifactViewerSessionMark(accessToken),
                conversation = raftArtifactViewerHostConversationOrNull(conversationId),
                hostHead = raftArtifactViewerHostHeadOrNull(hostHead),
                langTag = raftEmbeddedWebLangOrNull(langTag),
                renderedArtifact = false,
                standaloneWindow = slotKey.endsWith(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX),
            )
        trimKeptSlots()
    }

    /** A new document was loaded for [scope] under [slotKey] with [conversationId], [hostHead], and [langTag] latched. */
    fun noteKeptBoot(
        scope: RaftArtifactViewerScope?,
        conversationId: String?,
        hostHead: Int? = null,
        langTag: String? = null,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ) {
        if (!matchesAccount(scope) || slotKey.isBlank()) return
        val existing = keptSlots.remove(slotKey)?.takeIf { it.serverId == scope!!.serverId }
            ?: KeptSlotState(
                serverId = scope!!.serverId,
                standaloneWindow = slotKey.endsWith(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX),
            )
        keptSlots[slotKey] =
            existing.copy(
                conversation = raftArtifactViewerHostConversationOrNull(conversationId),
                hostHead = raftArtifactViewerHostHeadOrNull(hostHead),
                langTag = raftEmbeddedWebLangOrNull(langTag),
            )
        trimKeptSlots()
    }

    /** The shown viewer's document under [slotKey] got [accessToken] (a rotation synced while on screen). */
    fun noteKeptSession(
        scope: RaftArtifactViewerScope?,
        accessToken: String,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ) {
        val existing = slotFor(scope, slotKey) ?: return
        keptSlots[slotKey] = existing.copy(sessionMark = raftArtifactViewerSessionMark(accessToken))
    }

    /** Atomically moves slot metadata from [fromSlotKey] (e.g. prewarm) to [toSlotKey] (a concrete Artifact). */
    fun promoteKeptSlot(
        scope: RaftArtifactViewerScope?,
        fromSlotKey: String,
        toSlotKey: String,
    ): Boolean {
        if (!matchesAccount(scope) || fromSlotKey.isBlank() || toSlotKey.isBlank()) return false
        if (fromSlotKey == toSlotKey) return slotFor(scope, fromSlotKey) != null
        val existing = slotFor(scope, fromSlotKey) ?: return false
        keptSlots.remove(fromSlotKey)
        keptSlots.remove(toSlotKey)
        keptSlots[toSlotKey] = existing.copy(
            standaloneWindow = toSlotKey.endsWith(RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX),
        )
        trimKeptSlots()
        return true
    }

    /** Whether the kept document under [slotKey] shows exactly [target] for [scope] (either id form). */
    fun keptDocumentShows(
        scope: RaftArtifactViewerScope?,
        target: ArtifactLinkTarget,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ): Boolean =
        slotFor(scope, slotKey)?.document?.target?.key == target.key

    /** Whether [slotKey] has already rendered and parked a real Artifact (not just `raft-app-warm`). */
    fun keptDocumentRenderedArtifact(
        scope: RaftArtifactViewerScope?,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ): Boolean =
        slotFor(scope, slotKey)?.renderedArtifact == true

    /** Whether [slotKey]'s recorded session token matches [accessToken]. */
    fun keptDocumentSessionMatches(
        scope: RaftArtifactViewerScope?,
        accessToken: String,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ): Boolean {
        val mark = slotFor(scope, slotKey)?.sessionMark ?: return false
        return mark == raftArtifactViewerSessionMark(accessToken)
    }

    /**
     * Whether the kept document of [scope] under [slotKey] may be shown again (as it is, or routed
     * to another Artifact): only with the session it was parked with, and only for the conversation,
     * head height, and UI language it was booted with ([conversationId], [hostHead], [langTag]).
     */
    fun keptDocumentUsable(
        scope: RaftArtifactViewerScope?,
        accessToken: String,
        conversationId: String? = null,
        hostHead: Int? = null,
        langTag: String? = null,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ): Boolean {
        val slot = slotFor(scope, slotKey) ?: return false
        return slot.sessionMark != null &&
            slot.sessionMark == raftArtifactViewerSessionMark(accessToken) &&
            slot.conversation == raftArtifactViewerHostConversationOrNull(conversationId) &&
            slot.hostHead == raftArtifactViewerHostHeadOrNull(hostHead) &&
            slot.langTag == raftEmbeddedWebLangOrNull(langTag)
    }

    /** 403/404 (the Artifact is gone or not theirs): its header and any kept slots showing it in [scope] go. */
    fun evict(scope: RaftArtifactViewerScope?, id: String) {
        if (!matchesAccount(scope)) return
        val serverId = scope!!.serverId
        val canonical = artifactCanonicalId(id)
        headers.remove(serverId to id)
        headers.remove(serverId to canonical)
        val matchingSlots =
            keptSlots.entries
                .filter { (_, slot) -> slot.serverId == serverId && slot.document?.target?.canonicalId == canonical }
                .map { it.key }
        for (slotKey in matchingSlots) {
            dropKeptSlot(slotKey)
        }
    }

    /**
     * Drops any standalone-window keep-alive slots belonging to ([serverId], [canonicalArtifactId])
     * without disturbing main-window slots or other servers (`#proj-mobile:#742`).
     */
    fun dropStandaloneSlots(serverId: String, canonicalArtifactId: String) {
        val cleanServer = serverId.trim()
        val canonical = artifactCanonicalId(canonicalArtifactId)
        if (cleanServer.isEmpty() || canonical.isEmpty()) return
        val matchingSlots =
            keptSlots.entries
                .filter { (_, slot) ->
                    slot.standaloneWindow &&
                        slot.serverId == cleanServer &&
                        (slot.document == null || slot.document.target.canonicalId == canonical)
                }
                .map { it.key }
        for (slotKey in matchingSlots) {
            dropKeptSlot(slotKey)
        }
    }

    /**
     * The viewer's document under [slotKey] left its Artifact (its original message, the server
     * after a Delete) or failed: drop only that slot without disturbing other parked Artifacts.
     */
    fun forgetKeptDocument(
        scope: RaftArtifactViewerScope?,
        slotKey: String = scope?.keepAliveKey.orEmpty(),
    ) {
        if (!matchesAccount(scope) || slotKey.isBlank()) return
        val existing = keptSlots[slotKey]
        if (existing != null && existing.serverId != scope!!.serverId) return
        dropKeptSlot(slotKey)
    }

    /** Removes stale slot metadata without evicting any pooled WebView (used on in-place Artifact switches). */
    fun forgetSlotMetadataOnly(
        scope: RaftArtifactViewerScope?,
        slotKey: String,
    ) {
        if (slotFor(scope, slotKey) == null) return
        keptSlots.remove(slotKey)
    }

    /** Sign-out, an account or environment switch. */
    fun clear() {
        accountSubject = null
        headers.clear()
        keptSlots.clear()
        onKeptDocumentDropped()
    }

    private fun matchesAccount(scope: RaftArtifactViewerScope?): Boolean =
        scope != null && scope.accountSubject == accountSubject

    private fun slotFor(scope: RaftArtifactViewerScope?, slotKey: String): KeptSlotState? {
        if (!matchesAccount(scope) || slotKey.isBlank()) return null
        return keptSlots[slotKey]?.takeIf { it.serverId == scope!!.serverId }
    }

    private fun adopt(next: RaftArtifactViewerScope) {
        val nextAccount = next.accountSubject
        if (accountSubject == nextAccount) return
        // Another account/environment/origin: nothing of the previous subject survives.
        // Same account across another server stays isolated per serverId without clearing.
        if (accountSubject != null) clear()
        accountSubject = nextAccount
    }

    private fun dropKeptSlot(slotKey: String) {
        keptSlots.remove(slotKey)
        // Always tell the host: a WebView may be kept (prewarmed) with no document recorded yet.
        onKeptSlotDropped(slotKey)
    }

    private fun trimKeptSlots() {
        while (keptSlots.size > maxEntries) {
            keptSlots.remove(keptSlots.keys.first())
        }
    }
}

/** A fingerprint of [accessToken] to tell sessions apart in memory; never logged, never the token. */
internal fun raftArtifactViewerSessionMark(accessToken: String): Int = accessToken.trim().hashCode()

internal data class RaftArtifactKeptDocument(val target: ArtifactLinkTarget, val documentUrl: String)

/** The process' viewer memory; dropping all clears the pool, dropping one slot evicts only that slot. */
internal object RaftArtifactViewerMemory {
    val cache =
        RaftArtifactViewerCache(
            onKeptDocumentDropped = ::raftWebViewKeepAliveClear,
            onKeptSlotDropped = ::raftWebViewKeepAliveDrop,
        )

    /** Sign-out / account switch (with the other per-viewer memory caches). */
    fun clear() = cache.clear()
}

/** Resolves the keep-alive slot key for an Artifact viewer open (`useMultiSlot` vs legacy single-slot). */
internal fun raftArtifactViewerSlotKey(
    scope: RaftArtifactViewerScope,
    target: ArtifactLinkTarget,
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    useMultiSlot: Boolean = true,
    standaloneWindow: Boolean = false,
): String =
    if (useMultiSlot) {
        scope.artifactKeepAliveKey(target, conversationId, hostHead, langTag, standaloneWindow)
    } else if (standaloneWindow) {
        "${scope.keepAliveKey}$RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_SLOT_SUFFIX"
    } else {
        scope.keepAliveKey
    }

/** Whether [url] is the prewarm placeholder route (`/artifacts/raft-app-warm`) on [webOrigin]. */
internal fun raftArtifactViewerIsWarmUrl(
    url: String,
    webOrigin: String,
): Boolean {
    val origin = raftWebOriginOf(url) ?: return false
    if (origin != raftWebOriginOf(webOrigin)) return false
    val rest = url.substringAfter("://", "")
    val start = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val path = if (start < 0) "/" else rest.substring(start).substringBefore('#').substringBefore('?')
    val segments = path.split('/').filter { it.isNotEmpty() }
    val artifact = if (segments.size >= 2 && segments[0] == "s") segments.drop(2) else segments
    return artifact.size == 2 && artifact[0] == "artifacts" && artifact[1] == RAFT_ARTIFACT_VIEWER_WARM_SEGMENT
}

private val RAFT_ARTIFACT_VIEWER_SYNC_VERSION_REGEX = Regex("^[1-9][0-9]{0,8}$")

/**
 * Host-side allowlist for pushing runtime `slock_access_token` updates into an Artifact viewer
 * WebView (Tenny's 3 rules in #triage:862a7273, aligned with web `hostAccessTokenSurfaceForPathname`
 * surface `"artifact"`):
 * - Top-level URL MUST be on [webOrigin] (never content domain `*.w.raftusercontent.com`, embed
 *   origin, or any third-party host).
 * - Pathname MUST strictly match `/artifacts/:id(?:/v/:n)?` or `/s/:slug/artifacts/:id(?:/v/:n)?`
 *   where `:id` is a valid Artifact ID ([artifactIdOrNull], automatically excluding list pages and
 *   `/artifacts/raft-app-warm`) and `:n` is a positive decimal version.
 */
internal fun raftArtifactViewerAllowsAccessTokenSyncUrl(
    url: String?,
    webOrigin: String,
): Boolean {
    val clean = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val expectedOrigin = raftWebOriginOf(webOrigin) ?: return false
    val actualOrigin = raftWebOriginOf(clean) ?: return false
    if (actualOrigin != expectedOrigin) return false
    val host = actualOrigin.substringAfter("://").substringBefore(':')
    if (isArtifactContentHost(host)) return false
    val rest = clean.substringAfter("://", "")
    val start = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val rawPath = if (start < 0) "/" else rest.substring(start).substringBefore('#').substringBefore('?')
    if (!rawPath.startsWith("/")) return false
    val normalizedPath = rawPath.trimEnd('/').ifEmpty { "/" }
    if (normalizedPath == "/") return false
    val segments = normalizedPath.removePrefix("/").split('/')
    if (segments.any { it.isEmpty() }) return false
    val artifactSegments =
        when {
            segments.firstOrNull() == "artifacts" -> segments
            segments.size >= 4 && segments[0] == "s" && segments[2] == "artifacts" -> segments.drop(2)
            else -> return false
        }
    val id = artifactSegments.getOrNull(1) ?: return false
    if (id == RAFT_ARTIFACT_VIEWER_WARM_SEGMENT || artifactIdOrNull(id) == null) return false
    return when (artifactSegments.size) {
        2 -> true
        4 -> artifactSegments[2] == "v" && RAFT_ARTIFACT_VIEWER_SYNC_VERSION_REGEX.matches(artifactSegments[3])
        else -> false
    }
}

/**
 * In-document JS counterpart to [raftArtifactViewerAllowsAccessTokenSyncUrl], executed inside the
 * top-level + origin guard BEFORE writing `slock_access_token` or dispatching
 * `raft:host-access-token-updated` (eliminating TOCTOU races if the WebView navigated between host
 * check and JS execution).
 */
internal const val RAFT_ARTIFACT_VIEWER_ACCESS_TOKEN_PATH_GUARD_JS: String =
    """var __raftPath = (window.location.pathname || '').replace(/\/+$/, '') || '/'; var __raftMatch = /^(?:\/s\/[^/]+)?\/artifacts\/([^/]+)(?:\/v\/([1-9][0-9]{0,8}))?$/.exec(__raftPath); if (!__raftMatch) return; var __raftId = __raftMatch[1]; if (__raftId === 'raft-app-warm' || !(/^pt_[A-Za-z0-9-]{1,64}$/.test(__raftId) || /^[1-9A-HJ-NP-Za-km-z]{22}$/.test(__raftId))) return;"""

/**
 * Whether a parked document currently at [url] already shows [target] (exact canonical Artifact ID
 * and pinned-vs-latest version), so reattaching it needs zero navigation or reload.
 */
internal fun raftArtifactViewerKeptUrlMatchesTarget(
    url: String,
    webOrigin: String,
    target: ArtifactLinkTarget,
): Boolean {
    val stay =
        raftArtifactViewerNavigation(raftArtifactViewerStripCloseFragment(url), webOrigin, target.id)
            as? RaftArtifactViewerNavigation.Stay ?: return false
    return stay.version == target.version
}

/** Result of resolving a parked keep-alive slot (direct per-artifact hit, promoted prewarm, or miss). */
internal data class RaftArtifactKeptResolution(
    val slotKey: String,
    val document: RaftWebViewKeptDocument?,
    val showsTarget: Boolean,
    val alreadyNavigated: Boolean,
    val promotedPrewarm: Boolean,
    val renderedArtifact: Boolean,
)

/**
 * Read-only Frame-1 check for whether a warm, already-rendered parked slot showing [target] is
 * ready to draw its own toolbar (`hostToolbar=1`) immediately without flashing the native header
 * or loading splash cover.
 */
internal fun raftArtifactViewerInitialWarmBarReady(
    scope: RaftArtifactViewerScope?,
    target: ArtifactLinkTarget,
    accessToken: String?,
    conversationId: String?,
    hostHead: Int?,
    langTag: String?,
    useMultiSlot: Boolean,
    reloadIfShowsTarget: Boolean = false,
    cache: RaftArtifactViewerCache = RaftArtifactViewerMemory.cache,
    readKept: (String) -> RaftWebViewKeptDocument? = ::raftWebViewKeptDocument,
    /** Whether Desktop Mode is offered here: a kept document must have latched the same `hostMenu`; null: not checked. */
    desktopModeOffered: Boolean? = null,
    /** Whether the float window is offered here ([raftArtifactViewerOffersFloatWindow]); checked with [desktopModeOffered]. */
    floatWindowOffered: Boolean = true,
    /** Whether "Open in new window" is offered here ([raftArtifactViewerOffersOpenInNewWindow]); checked with [desktopModeOffered]. */
    openInNewWindowOffered: Boolean = false,
    /** True when hosted in an independent standalone iPad Artifact window (`|win=standalone`). */
    standaloneWindow: Boolean = false,
): Boolean {
    if (reloadIfShowsTarget || scope == null || accessToken.isNullOrBlank()) return false
    val slotKey = raftArtifactViewerSlotKey(scope, target, conversationId, hostHead, langTag, useMultiSlot, standaloneWindow)
    val kept = readKept(slotKey) ?: return false
    if (!raftArtifactViewerKeptDocumentHasEmbedContract(kept)) return false
    if (desktopModeOffered != null && !raftArtifactViewerKeptDocumentHostMenuMatches(kept, desktopModeOffered, floatWindowOffered, openInNewWindowOffered)) return false
    if (!cache.keptDocumentUsable(scope, accessToken, conversationId, hostHead, langTag, slotKey)) return false
    if (!raftArtifactViewerKeptUrlMatchesTarget(kept.currentUrl, scope.webOrigin, target)) return false
    return raftArtifactViewerKeptPageDrewBar(kept.currentUrl)
}

/**
 * Resolves the keep-alive slot for opening [target] under [scope]:
 * 1. Checks [raftArtifactViewerSlotKey] directly (per-artifact slot in `compose/web-container`,
 *    server-wide slot in legacy mode), dropping only that slot if its embed contract or latched
 *    session/conversation/head/language no longer matches, or when [reloadIfShowsTarget] is true
 *    (opening to a specific comment requires mounting `ArtifactStandalonePage` with `?comment=`).
 * 2. In multi-slot mode, if no direct slot exists, promotes a compatible `raft-app-warm` prewarm
 *    slot (`scope.keepAliveKey` -> `primarySlotKey`) so prewarm never leaks or wastes a pool slot.
 */
internal fun resolveRaftArtifactViewerKeptSlot(
    scope: RaftArtifactViewerScope,
    target: ArtifactLinkTarget,
    accessToken: String,
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    useMultiSlot: Boolean = true,
    reloadIfShowsTarget: Boolean = false,
    cache: RaftArtifactViewerCache = RaftArtifactViewerMemory.cache,
    readKept: (String) -> RaftWebViewKeptDocument? = ::raftWebViewKeptDocument,
    promoteKept: (fromKey: String, toKey: String) -> Boolean = ::raftWebViewKeepAlivePromote,
    dropKept: (String) -> Unit = ::raftWebViewKeepAliveDrop,
    onDroppedReason: (String) -> Unit = {},
    /** Whether Desktop Mode is offered where it opens: a kept or warm document booted with the other `hostMenu`
     * ([raftArtifactViewerKeptDocumentHostMenuMatches]) is dropped; null: not checked.
     */
    desktopModeOffered: Boolean? = null,
    /** Whether the float window is offered where it opens ([raftArtifactViewerOffersFloatWindow]); checked with [desktopModeOffered]. */
    floatWindowOffered: Boolean = true,
    /** Whether "Open in new window" is offered where it opens ([raftArtifactViewerOffersOpenInNewWindow]); checked with [desktopModeOffered]. */
    openInNewWindowOffered: Boolean = false,
    /** True when hosted in an independent standalone iPad Artifact window (`|win=standalone`). */
    standaloneWindow: Boolean = false,
): RaftArtifactKeptResolution {
    val primarySlotKey = raftArtifactViewerSlotKey(scope, target, conversationId, hostHead, langTag, useMultiSlot, standaloneWindow)
    val directCandidate = readKept(primarySlotKey)
    if (directCandidate != null) {
        if (!raftArtifactViewerKeptDocumentHasEmbedContract(directCandidate)) {
            onDroppedReason("embed_contract_missing")
            cache.forgetKeptDocument(scope, primarySlotKey)
            dropKept(primarySlotKey)
        } else if (desktopModeOffered != null && !raftArtifactViewerKeptDocumentHostMenuMatches(directCandidate, desktopModeOffered, floatWindowOffered, openInNewWindowOffered)) {
            onDroppedReason("host_menu_changed")
            cache.forgetKeptDocument(scope, primarySlotKey)
            dropKept(primarySlotKey)
        } else if (cache.keptDocumentUsable(scope, accessToken, conversationId, hostHead, langTag, primarySlotKey)) {
            val urlMatchesTarget =
                raftArtifactViewerKeptUrlMatchesTarget(directCandidate.currentUrl, scope.webOrigin, target)
            if (urlMatchesTarget && reloadIfShowsTarget) {
                onDroppedReason("opening_comment_requires_mount")
                cache.forgetKeptDocument(scope, primarySlotKey)
                dropKept(primarySlotKey)
            } else {
                val cacheShowsTarget = cache.keptDocumentShows(scope, target, primarySlotKey)
                val isWarmRoute = raftArtifactViewerIsWarmUrl(directCandidate.currentUrl, scope.webOrigin)
                val alreadyNavigated =
                    if (useMultiSlot) {
                        urlMatchesTarget || (cacheShowsTarget && isWarmRoute)
                    } else {
                        cacheShowsTarget && (urlMatchesTarget || isWarmRoute)
                    }
                return RaftArtifactKeptResolution(
                    slotKey = primarySlotKey,
                    document = directCandidate,
                    showsTarget = urlMatchesTarget,
                    alreadyNavigated = alreadyNavigated,
                    promotedPrewarm = false,
                    renderedArtifact = cache.keptDocumentRenderedArtifact(scope, primarySlotKey),
                )
            }
        } else {
            onDroppedReason("session_conversation_or_head_changed")
            cache.forgetKeptDocument(scope, primarySlotKey)
            dropKept(primarySlotKey)
        }
    }

    if (useMultiSlot && !standaloneWindow) {
        val prewarmKey = scope.keepAliveKey
        val warmCandidate = readKept(prewarmKey)
        if (warmCandidate != null) {
            val isWarmRoute = raftArtifactViewerIsWarmUrl(warmCandidate.currentUrl, scope.webOrigin)
            if (!raftArtifactViewerKeptDocumentHasEmbedContract(warmCandidate)) {
                onDroppedReason("prewarm_embed_contract_missing")
                cache.forgetKeptDocument(scope, prewarmKey)
                dropKept(prewarmKey)
            } else if (desktopModeOffered != null && !raftArtifactViewerKeptDocumentHostMenuMatches(warmCandidate, desktopModeOffered, floatWindowOffered, openInNewWindowOffered)) {
                // Left warm (as one for another conversation is): a viewer where the offer matches may still take it.
                onDroppedReason("prewarm_host_menu_skipped")
            } else if (isWarmRoute && cache.keptDocumentUsable(scope, accessToken, conversationId, hostHead, langTag, prewarmKey)) {
                if (promoteKept(prewarmKey, primarySlotKey)) {
                    cache.promoteKeptSlot(scope, prewarmKey, primarySlotKey)
                    return RaftArtifactKeptResolution(
                        slotKey = primarySlotKey,
                        document = warmCandidate,
                        showsTarget = false,
                        alreadyNavigated = false,
                        promotedPrewarm = true,
                        renderedArtifact = false,
                    )
                }
            } else if (!cache.keptDocumentSessionMatches(scope, accessToken, prewarmKey)) {
                onDroppedReason("prewarm_session_changed")
                cache.forgetKeptDocument(scope, prewarmKey)
                dropKept(prewarmKey)
            }
        }
    }

    return RaftArtifactKeptResolution(
        slotKey = primarySlotKey,
        document = null,
        showsTarget = false,
        alreadyNavigated = false,
        promotedPrewarm = false,
        renderedArtifact = false,
    )
}

/** `scheme://host[:port]`, lower case, default ports dropped; null for anything but http(s). */
internal fun raftWebOriginOf(url: String): String? {
    val value = url.trim()
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = value.substring(0, schemeEnd).lowercase()
    if (scheme != "https" && scheme != "http") return null
    val rest = value.substring(schemeEnd + 3)
    val authority = rest.substring(0, rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it })
    if (authority.isEmpty() || '@' in authority || authority.startsWith("[")) return null
    val host = authority.substringBefore(':').lowercase().trimEnd('.')
    if (host.isEmpty() || host.any { !(it.isLetterOrDigit() || it == '.' || it == '-') }) return null
    val portText = authority.substringAfter(':', "")
    val port =
        if (portText.isEmpty()) null
        else portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val defaultPort = if (scheme == "https") 443 else 80
    return if (port == null || port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
}

/** Only a top-level page of [webOrigin] itself, never the content domain or a ticket-bearing URL. */
internal fun raftArtifactViewerDocumentUrlIsKeepable(webOrigin: String, documentUrl: String): Boolean {
    val origin = raftWebOriginOf(documentUrl) ?: return false
    if (origin != raftWebOriginOf(webOrigin)) return false
    val host = origin.substringAfter("://").substringBefore(':')
    if (isArtifactContentHost(host)) return false
    val lower = documentUrl.lowercase()
    return "ticket=" !in lower && "/_raft/" !in lower
}

/** The web viewer page for [target]: the canonical link's page on the environment's web origin. */
internal fun raftArtifactViewerPageUrl(webBaseUrl: String, target: ArtifactLinkTarget): String =
    artifactWebUrl(webBaseUrl, target)

/** The path of [raftArtifactViewerPageUrl] (what client-side navigation pushes). */
internal fun raftArtifactViewerPagePath(target: ArtifactLinkTarget): String =
    "/artifacts/" + target.id + (target.version?.let { "/v/$it" } ?: "")

/**
 * The embed contract's query (`embed=raft-settings-v1&shell=host`, slock `packages/web/src/embed.ts`,
 * honoured by the Artifact page since slock #11691): the App draws the title bar (Back, the title),
 * and the page draws no second one but keeps its own toolbar under it (where it lives, its original
 * message, presence, Comments, Find, ⋯ with every action the web has). No `chrome=none` (slock
 * #12362, owner decision 2026-11-10): that drops the toolbar and with it most of the web's actions.
 * The web reads it once, from the document's entry URL, and keeps it for the session.
 *
 * `back=host` asks the page for a Back at its toolbar's left edge that closes the viewer by setting
 * its address's fragment to `#host=close` ([raftArtifactViewerNavigation]), the same address-only
 * contract as `#panel=` (no bridge). Proposed to the web (2026-11-10); a web that does not know it
 * ignores it, and the App's own bar keeps Back meanwhile.
 */
internal fun raftArtifactViewerBaseEmbedQuery(
    desktopModeOffered: Boolean = true,
    floatWindowOffered: Boolean = true,
    rowExpandOffered: Boolean = false,
    hostOpen: String = RAFT_ARTIFACT_VIEWER_HOST_OPEN_MESSAGE_PERSON,
    openInNewWindowOffered: Boolean = false,
): String =
    "embed=$SharedSettingsEmbedContract&shell=$SharedSettingsEmbedHostShell&back=$RAFT_ARTIFACT_VIEWER_HOST_BACK" +
        "&$RAFT_ARTIFACT_VIEWER_HOST_MENU_PARAM=${raftArtifactViewerHostMenu(desktopModeOffered, floatWindowOffered, rowExpandOffered, openInNewWindowOffered)}" +
        "&$RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM=$hostOpen"

/** [raftArtifactViewerBaseEmbedQuery] where Desktop Mode and the float window are offered (every App item in `hostMenu`). */
internal val RaftArtifactViewerEmbedQuery: String = raftArtifactViewerBaseEmbedQuery(desktopModeOffered = true)

/**
 * One bar (artin, "双栏什么时候可以解决"; proposed to the web 2026-11-12): `hostMenu` names the App's
 * own items the page may put in its ⋯ ([RaftArtifactViewerHostAction]; a web that does not know it
 * ignores it). A tap sets the address's fragment to `#host=<name>`, as Back's `#host=close`. Desktop
 * Mode's state is `hostDesktop=on|off` in the query (absent: not offered here), kept there by the App
 * ([raftArtifactViewerHostDesktopScript]). A page that draws the App's items and Back in its toolbar
 * says so with `hostToolbar=1` in its address ([raftArtifactViewerPageDrawsHostBar]): only then does
 * the App leave its own bar out.
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_MENU_PARAM = "hostMenu"
internal const val RAFT_ARTIFACT_VIEWER_HOST_DESKTOP_PARAM = "hostDesktop"
internal const val RAFT_ARTIFACT_VIEWER_HOST_TOOLBAR_PARAM = "hostToolbar"

/**
 * The conversation the Artifact was opened from (botiverse/slock #15103, #proj-workspace:#309):
 * `hostConversation=<id>`, with the host shell and `hostMenu`, makes the page's title the menu of
 * the Artifacts this person recently opened there (kept in the WebView's storage). Picking one moves
 * the page to `/artifacts/<id>` in place (the web's keeper keeps the App's params), without a new
 * `hostLoaded=1` ([raftArtifactViewerSwitchesInPlace], which also follows Feed Artifact row moves
 * in full-screen viewers). Set only where the App opens an Artifact from
 * a conversation (its messages, its Files); for a thread it is the channel it belongs to, as the web
 * records one opened from a thread beside its channel; a task conversation sends none (the web's task
 * dialog keeps the plain title and records nothing). The web latches it per
 * document, as the rest of the embed contract ([RaftArtifactViewerCache.keptDocumentUsable]).
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_CONVERSATION_PARAM = "hostConversation"

/** [conversationId] as the web takes it (slock `embed.ts`: `[A-Za-z0-9_-]{1,64}`), else null (none is sent). */
internal fun raftArtifactViewerHostConversationOrNull(conversationId: String?): String? =
    conversationId?.trim()?.takeIf { id -> id.length in 1..64 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' } }

/**
 * The head the page's toolbar lines up with in the wide layout's Artifact column (agreed with the web owner):
 * `hostHead=<n>`, the shell's head height (`RaftTheme.controls.headHeight` as a whole number of CSS px, which map
 * 1:1 to dp: 56 by touch, 44 with a mouse). The page then draws its toolbar as one row exactly that tall, so once it
 * draws the only bar (`hostToolbar=1`) its bottom line is the one of the conversation's head beside it. The viewer as
 * a page of its own (a phone; on a tablet, one opened from Artifacts home or Activity) sends none, and the page keeps
 * its phone toolbar (two rows, as tall as its content). The web reads it once per document, with the rest of the
 * embed contract ([RaftArtifactViewerCache.keptDocumentUsable]), and its keeper puts it back where a navigation
 * dropped it; the App keeps the address saying the current one ([raftArtifactViewerHostHeadScript]).
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_HEAD_PARAM = "hostHead"

/** [px] as the web takes it (36 to 96 CSS px), else null (none is sent). */
internal fun raftArtifactViewerHostHeadOrNull(px: Int?): Int? = px?.takeIf { it in 36..96 }

/**
 * The `hostHead` a viewer sends: in the Artifact column ([inColumn]) the shell's [headHeight] (the conversation's
 * head beside it has the same, `RaftTheme.controls.headHeight`), in whole CSS px; as a page of its own, none.
 */
internal fun raftArtifactViewerHostHead(inColumn: Boolean, headHeight: Dp): Int? =
    if (inColumn) raftArtifactViewerHostHeadOrNull(headHeight.value.roundToInt()) else null

/** The `hostHead` [url] carries, as the web takes it; null: none. */
internal fun raftArtifactViewerHostHeadIn(url: String): Int? =
    raftArtifactViewerHostHeadOrNull(raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_HEAD_PARAM)?.toIntOrNull())

/**
 * The page's hand-over signal (#proj-workspace:#302, botiverse/slock #15036 `markHostPageShown`):
 * inside the App's shell (`embed=raft-settings-v1&shell=host`) the page writes `hostLoaded=1` into
 * its query (`history.replaceState`, as `hostToolbar=1`) once per document, at the moment its splash
 * would start its ending (the frame's page loaded, or the drawn file arrived), or 150 ms after a
 * failure left no splash on screen. A stale one is dropped as a document starts. Nothing is written
 * on in-page reuse (a kept page routed to another Artifact or version). The App's splash covers a
 * fresh load until then ([raftArtifactViewerLoadingIndicator], [raftArtifactViewerPageSaysLoaded]).
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_LOADED_PARAM = "hostLoaded"

/**
 * The `#host=<name>` actions the App offers the page's controls. [CopyLink] is no item of its own:
 * a page that sees it declared routes its own Copy link here (the WebView's `navigator.clipboard`
 * write fails silently on some Android devices, Hands d292d99f), and the App copies the canonical
 * link itself. [ShareLink] (botiverse/slock #16442, #proj-workspace:#375) lets the phone Share
 * drawer's "Share to other apps" open the native system share sheet for the Artifact's canonical
 * link.
 */
internal enum class RaftArtifactViewerHostAction(val wireName: String) {
    DesktopMode("desktop-mode"),
    CopyLink("copy-link"),
    ShareLink("share-link"),
    FloatWindow("float-window"),

    /**
     * The row's Expand for the Artifact column (#proj-mobile:#636; web RowExpandAction, region `artifact`): the page
     * draws it as a window control after its ⋯ where the App says its state (`hostExpanded=on|off`,
     * [RAFT_ARTIFACT_VIEWER_HOST_EXPANDED_PARAM]; absent: not offered now), and a tap asks the App with
     * `#host=row-expand` to expand the column to fill the row, or restore it. Named in `hostMenu` only in a column
     * ([raftArtifactViewerEmbedQuery]: where it sends `hostHead`), never on a page of its own.
     */
    RowExpand("row-expand"),

    /**
     * Opens the Artifact in its own iPadOS `UIWindowScene` (#proj-mobile:#742, web `botiverse/slock#20164`).
     * Rendered first in its own top group in the page's ⋯ menu. Never declared inside a standalone Artifact window
     * itself ([raftArtifactViewerOffersOpenInNewWindow]).
     */
    OpenInNewWindow("open-in-new-window"),
}

/**
 * Every [RaftArtifactViewerHostAction] a viewer as a page of its own offers, comma-separated (a const:
 * [RaftArtifactViewerEmbedQuery] is read before it). [RaftArtifactViewerHostAction.RowExpand] is the Artifact column's.
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_MENU = "desktop-mode,copy-link,share-link,float-window"

/** [RAFT_ARTIFACT_VIEWER_HOST_MENU] without Desktop Mode: where it is not offered ([raftArtifactViewerOffersDesktopMode]). */
internal const val RAFT_ARTIFACT_VIEWER_HOST_MENU_WITHOUT_DESKTOP = "copy-link,share-link,float-window"

/**
 * The `hostMenu` a document is booted with (agreed with the web owner, 1.40.0): `desktop-mode` only where Desktop Mode
 * is offered here ([desktopModeOffered], [raftArtifactViewerOffersDesktopMode]), `float-window` only where the float
 * window is ([floatWindowOffered], [raftArtifactViewerOffersFloatWindow]: not in the Artifact column). The web draws its
 * ⋯ strictly by this list and latches it once per document, so an item it shows must work: the App ignores
 * `#host=desktop-mode` / `#host=float-window` where it is not offered, and a document booted with another list is not
 * reused ([raftArtifactViewerKeptDocumentHostMenuMatches]) and is reloaded when the offer changes while it is shown (a
 * column resized across [RaftFilePreviewDesktopViewportWidth]).
 */
internal fun raftArtifactViewerHostMenu(
    desktopModeOffered: Boolean,
    floatWindowOffered: Boolean = true,
    /** In the Artifact column ([RaftArtifactViewerHostAction.RowExpand]): its state is `hostExpanded`, kept live. */
    rowExpandOffered: Boolean = false,
    /** On iPad main-shell viewers ([RaftArtifactViewerHostAction.OpenInNewWindow]): never offered inside a standalone window. */
    openInNewWindowOffered: Boolean = false,
): String =
    RaftArtifactViewerHostAction.entries
        .filter {
            when (it) {
                RaftArtifactViewerHostAction.DesktopMode -> desktopModeOffered
                RaftArtifactViewerHostAction.FloatWindow -> floatWindowOffered
                RaftArtifactViewerHostAction.RowExpand -> rowExpandOffered
                RaftArtifactViewerHostAction.OpenInNewWindow -> openInNewWindowOffered
                else -> true
            }
        }
        .joinToString(",") { it.wireName }

/**
 * Whether "Open in new window" is offered for a viewer (#proj-mobile:#742): only when the platform supports
 * standalone Artifact scenes (iPad / iPad-on-Mac multi-scene) and never inside a standalone Artifact window itself.
 */
internal fun raftArtifactViewerOffersOpenInNewWindow(
    standaloneWindow: Boolean,
    supportsStandaloneWindow: Boolean = raftPlatformSupportsStandaloneArtifactWindow(),
): Boolean =
    !standaloneWindow && supportsStandaloneWindow

/**
 * Whether the float window is offered for a viewer: not in the Artifact column (the column has no float window; the
 * App ignores `#host=float-window` there), not in a standalone Artifact window (`#proj-mobile:#742`), and only where
 * the platform has the in-app browser it floats in. Only what is known when the document boots: `hostMenu` is latched then.
 */
internal fun raftArtifactViewerOffersFloatWindow(
    inColumn: Boolean,
    supportsInAppBrowser: Boolean,
    standaloneWindow: Boolean = false,
): Boolean =
    !inColumn && !standaloneWindow && supportsInAppBrowser

/**
 * The App items the `hostMenu` in [url]'s query names (empty: none). The commas may come back encoded (`%2C`) from an
 * address the page rewrote (`URLSearchParams`).
 */
private fun raftArtifactViewerHostMenuNames(url: String): List<String> =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_MENU_PARAM)
        ?.replace("%2C", ",")
        ?.replace("%2c", ",")
        ?.split(',')
        ?.map { it.trim() }
        .orEmpty()

/** Whether the `hostMenu` in [url]'s query names Desktop Mode (false: none, or one without it). */
internal fun raftArtifactViewerHostMenuOffersDesktop(url: String): Boolean =
    RaftArtifactViewerHostAction.DesktopMode.wireName in raftArtifactViewerHostMenuNames(url)

/** Whether the `hostMenu` in [url]'s query names the float window (false: none, or one without it). */
internal fun raftArtifactViewerHostMenuOffersFloatWindow(url: String): Boolean =
    RaftArtifactViewerHostAction.FloatWindow.wireName in raftArtifactViewerHostMenuNames(url)

/** Whether the `hostMenu` in [url]'s query names "Open in new window" (false: none, or one without it). */
internal fun raftArtifactViewerHostMenuOffersOpenInNewWindow(url: String): Boolean =
    RaftArtifactViewerHostAction.OpenInNewWindow.wireName in raftArtifactViewerHostMenuNames(url)

/** The address the kept document [kept] booted from: its WebView's configured source, else its current address. */
private fun raftArtifactViewerKeptBootUrl(kept: RaftWebViewKeptDocument): String =
    kept.src.takeUnless { it.isBlank() || it == "about:blank" } ?: kept.currentUrl

/**
 * Whether the kept document [kept] latched the `hostMenu` wanted now ([desktopModeOffered], [floatWindowOffered],
 * [openInNewWindowOffered]): the web reads it from the document's first address, which is the WebView's configured
 * source ([RaftWebViewKeptDocument.src]; its current address when none is known). One booted with another list would
 * show a Desktop Mode, float window, or Open in new window item that does nothing, or omit one that is offered.
 */
internal fun raftArtifactViewerKeptDocumentHostMenuMatches(
    kept: RaftWebViewKeptDocument,
    desktopModeOffered: Boolean,
    floatWindowOffered: Boolean = true,
    openInNewWindowOffered: Boolean = false,
): Boolean {
    val bootUrl = raftArtifactViewerKeptBootUrl(kept)
    return raftArtifactViewerHostMenuOffersDesktop(bootUrl) == desktopModeOffered &&
        raftArtifactViewerHostMenuOffersFloatWindow(bootUrl) == floatWindowOffered &&
        raftArtifactViewerHostMenuOffersOpenInNewWindow(bootUrl) == openInNewWindowOffered
}

/** What [url]'s fragment asks the App for (`#host=<request>`: the text after `host=`), or null when it asks for nothing. */
private fun raftArtifactViewerHostRequest(url: String): String? =
    url.substringAfter('#', "").takeIf { it.startsWith("host=") }?.removePrefix("host=")

/** The App action [url]'s fragment asks for (`#host=desktop-mode`, `#host=copy-link`, `#host=share-link`); null for any other. */
internal fun raftArtifactViewerHostAction(url: String): RaftArtifactViewerHostAction? {
    val name = raftArtifactViewerHostRequest(url) ?: return null
    return RaftArtifactViewerHostAction.entries.firstOrNull { it.wireName == name }
}

/**
 * `hostOpen=message,person` (web #proj-workspace:#351, #proj-workspace:#523): the App opens a
 * message (`message`) or an agent/human profile (`person`) the page links to itself. A page that
 * knows it does not route away: it stays on the Artifact and sets its address's fragment to
 * `#host=open&to=<encodeURIComponent(path and query)>`, as its other `#host=<name>` requests
 * (slock `artifactPageOpening.ts`: replaced, no history entry). A web that does not know `message`
 * routes itself to the message as before, and the viewer closes for it ([RaftArtifactViewerNavigation.OpenMessage]).
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM = "hostOpen"
internal const val RAFT_ARTIFACT_VIEWER_HOST_OPEN_MESSAGE = "message"
internal const val RAFT_ARTIFACT_VIEWER_HOST_OPEN_PERSON = "person"
internal const val RAFT_ARTIFACT_VIEWER_HOST_OPEN_MESSAGE_PERSON = "message,person"
private const val RAFT_ARTIFACT_VIEWER_HOST_OPEN_REQUEST_PREFIX = "open&to="

/**
 * The targets the `hostOpen` query parameter in [url] names (empty: none). Commas may come back
 * percent-encoded (`%2C`) when the page's keeper rewrites the query with `URLSearchParams`.
 */
internal fun raftArtifactViewerHostOpenNames(url: String): List<String> =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM)
        ?.replace("%2C", ",")
        ?.replace("%2c", ",")
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()

/** Whether [url] carries a `#host=open&to=…` request, whatever it names (handled or dropped, then taken off the address). */
internal fun raftArtifactViewerAsksHostOpen(url: String): Boolean =
    raftArtifactViewerHostRequest(url)?.startsWith(RAFT_ARTIFACT_VIEWER_HOST_OPEN_REQUEST_PREFIX) == true

/**
 * The message or task-conversation link the page at [url] asks the App to open (`#host=open&to=…`),
 * on [webOrigin], or null: no such request, or `to` is not a message or task conversation of this
 * site once decoded: `/s/<slug>/channel|dm/<id>?msg=<id>`, a thread's with `thread=`, or a task
 * conversation's with `task=<id>:task:<taskId>` (slock #16576, with or without `msg`). Anything
 * else is dropped: another path, an absolute or scheme-relative address, another host, a value
 * encoded twice, a bare conversation without `msg`/`task`, or a malformed `task=`. Identity only:
 * the shell resolves the link as one from outside the app.
 */
internal fun raftArtifactViewerHostOpenMessageLink(
    url: String,
    webOrigin: String,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): String? {
    val request = raftArtifactViewerHostRequest(url)?.takeIf { it.startsWith(RAFT_ARTIFACT_VIEWER_HOST_OPEN_REQUEST_PREFIX) } ?: return null
    val encoded = request.removePrefix(RAFT_ARTIFACT_VIEWER_HOST_OPEN_REQUEST_PREFIX)
    // One value, encoded once (encodeURIComponent leaves no `&`, `/`, `?` or `#`).
    if (encoded.isEmpty() || encoded.any { it == '&' || it == '/' || it == '?' || it == '#' || it == '+' }) return null
    val to = raftLinkPercentDecodeOrNull(encoded) ?: return null
    if (!to.startsWith("/s/") || to.any { it == '#' || it == '\\' || it == '@' || it.isWhitespace() || it < ' ' }) return null
    val origin = raftWebOriginOf(webOrigin) ?: return null
    val link = origin + to
    // The address is this site's and nothing else: the origin still is, after `to` was added.
    if (raftWebOriginOf(link) != origin) return null
    return link.takeIf {
        val parsed = parseRaftMessageLink(it, configuredWebUrl = webOrigin, appHosts = appHosts) ?: return@takeIf false
        parsed.messageId != null || parsed.isTask
    }
}

/** Whitelisted native person target decoded from `#host=open&to=/s/<slug>/(agent|human)/<id>`. */
internal data class RaftArtifactViewerHostOpenPerson(
    val serverSlug: String,
    val kind: MemberKind,
    val actorId: String,
)

/** Typed target resolved from an embedded viewer `#host=open&to=…` request. */
internal sealed interface RaftArtifactViewerHostOpenTarget {
    data class Message(val url: String) : RaftArtifactViewerHostOpenTarget
    data class Person(val person: RaftArtifactViewerHostOpenPerson) : RaftArtifactViewerHostOpenTarget
}

/**
 * Strictly whitelisted person profile target from `#host=open&to=…` on [webOrigin] (#proj-workspace:#523,
 * Tenny contract rule 2): accepts ONLY a single-percent-decoded `to` matching
 * `/s/<slug>/(agent|human)/<id>` with non-empty valid identifiers (`[A-Za-z0-9_-]{1,128}`), no query
 * `?`, no `#`, no extra path segments, no `.` or `..`, and no whitespace, control chars, `\`, `@`, or `%`.
 * Any other or untrusted `to` returns null and never triggers navigation.
 */
internal fun raftArtifactViewerHostOpenPersonLink(
    url: String,
    webOrigin: String,
): RaftArtifactViewerHostOpenPerson? {
    val origin = raftWebOriginOf(webOrigin) ?: return null
    if (raftWebOriginOf(url) != origin) return null
    val request =
        raftArtifactViewerHostRequest(url)
            ?.takeIf { it.startsWith(RAFT_ARTIFACT_VIEWER_HOST_OPEN_REQUEST_PREFIX) }
            ?: return null
    val encoded = request.removePrefix(RAFT_ARTIFACT_VIEWER_HOST_OPEN_REQUEST_PREFIX)
    if (encoded.isEmpty() || encoded.any { it == '&' || it == '/' || it == '?' || it == '#' || it == '+' }) return null
    val to = raftLinkPercentDecodeOrNull(encoded) ?: return null
    if (
        !to.startsWith("/s/") ||
        to.any { it == '?' || it == '#' || it == '%' || it == '\\' || it == '@' || it.isWhitespace() || it < ' ' || it == '\u007f' }
    ) {
        return null
    }
    if (raftWebOriginOf(origin + to) != origin) return null
    val segments = to.split('/')
    if (segments.size != 5 || segments[0].isNotEmpty() || segments[1] != "s") return null
    val serverSlug = segments[2]
    val kind =
        when (segments[3]) {
            "agent" -> MemberKind.Agent
            "human" -> MemberKind.Human
            else -> return null
        }
    val actorId = segments[4]
    if (!isRaftLinkIdentifier(serverSlug) || !isRaftLinkIdentifier(actorId)) return null
    return RaftArtifactViewerHostOpenPerson(
        serverSlug = serverSlug,
        kind = kind,
        actorId = actorId,
    )
}

/**
 * Resolves a `#host=open&to=…` request on [webOrigin] to a whitelisted [RaftArtifactViewerHostOpenTarget]
 * ([RaftArtifactViewerHostOpenTarget.Message] or [RaftArtifactViewerHostOpenTarget.Person]), or null
 * when untrusted / unsupported.
 */
internal fun raftArtifactViewerHostOpenTarget(
    url: String,
    webOrigin: String,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftArtifactViewerHostOpenTarget? {
    raftArtifactViewerHostOpenMessageLink(url, webOrigin, appHosts)?.let {
        return RaftArtifactViewerHostOpenTarget.Message(it)
    }
    raftArtifactViewerHostOpenPersonLink(url, webOrigin)?.let {
        return RaftArtifactViewerHostOpenTarget.Person(it)
    }
    return null
}

/**
 * Resolves [person]'s `serverSlug` against the viewer [scope] and authenticated [session]: matches
 * [scope]'s active server first, then any server the signed-in account is a member of in [session].
 * Returns null if the session does not match [scope] or the user is not a member of `serverSlug`.
 */
internal fun raftArtifactViewerResolveHostOpenPersonServerId(
    person: RaftArtifactViewerHostOpenPerson,
    scope: RaftArtifactViewerScope,
    session: StoredAuthSession?,
): String? {
    val activeSession = session ?: return null
    if (activeSession.user.id.trim() != scope.accountId) return null
    val targetSlug = person.serverSlug.trim()
    if (!isRaftLinkIdentifier(targetSlug)) return null
    val scopeServer =
        activeSession.servers.firstOrNull { server ->
            val slug = server.slug?.trim()
            server.id.trim() == scope.serverId && slug != null && slug.equals(targetSlug, ignoreCase = true)
        }
    if (scopeServer != null) return scopeServer.id.trim().takeIf { it.isNotEmpty() }
    val joinedServer =
        activeSession.servers.firstOrNull { server ->
            val slug = server.slug?.trim()
            slug != null && slug.equals(targetSlug, ignoreCase = true)
        }
    return joinedServer?.id?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Takes a handled `#host=open&to=…` request off the page's address, which gets [hash] back (the
 * fragment it had before, e.g. `#panel=comments`; blank: none). Replaced, as the page's own writes.
 */
internal fun raftArtifactViewerHostOpenTakenScript(webOrigin: String, hash: String): String {
    val previous = Json.encodeToString(String.serializer(), hash)
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        if (/^#host=open&to=/.test(window.location.hash)) {
          var url = new URL(window.location.href);
          url.hash = $previous;
          window.history.replaceState(window.history.state, '', url.href);
        }
        """.trimIndent(),
    )
}

/**
 * Takes a handled `#host=close` request ([RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT]) off the page's
 * address before parking or after reattaching a kept Artifact WebView, restoring [hash] (normalizing
 * `"host=close"` / `"#host=close"` to empty so the close fragment is never re-written).
 */
internal fun raftArtifactViewerHostCloseTakenScript(webOrigin: String, hash: String = ""): String {
    val closeToken = RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT.removePrefix("#")
    val normalizedHash = hash.removePrefix("#").takeUnless { it == closeToken }.orEmpty()
    val previous = Json.encodeToString(String.serializer(), normalizedHash)
    val closeFragment = Json.encodeToString(String.serializer(), RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT)
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        if (window.location.hash === $closeFragment) {
          var url = new URL(window.location.href);
          url.hash = $previous;
          window.history.replaceState(window.history.state, '', url.href);
        }
        """.trimIndent(),
    )
}

/**
 * Whether a `#host=<name>` [url] is a new tap: not the one last handled ([handledUrl]) while its
 * fragment was not yet taken off ([handledCleared] false: a platform's second callback, or Android's
 * reload for Desktop Mode at that address) or within [RAFT_ARTIFACT_VIEWER_HOST_ACTION_REPEAT_MS] of it.
 */
internal fun raftArtifactViewerHostActionIsNew(url: String, handledUrl: String?, handledCleared: Boolean, sinceHandledMs: Long): Boolean =
    url != handledUrl || (handledCleared && sinceHandledMs >= RAFT_ARTIFACT_VIEWER_HOST_ACTION_REPEAT_MS)

internal const val RAFT_ARTIFACT_VIEWER_HOST_ACTION_REPEAT_MS = 500L

private fun raftArtifactViewerQueryParam(url: String, name: String): String? =
    url.substringBefore('#').substringAfter('?', "").split('&')
        .firstOrNull { it.substringBefore('=') == name }
        ?.substringAfter('=', "")

/** Whether the page at [url] draws the only bar: its toolbar with Back and the App's items (`hostToolbar=1`). */
internal fun raftArtifactViewerPageDrawsHostBar(url: String): Boolean =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_TOOLBAR_PARAM) == "1"

/**
 * Whether [url] carries the host-shell embed contract (`embed=raft-settings-v1` and `shell=host`,
 * slock `embed.ts` `parseEmbedMode`). A full-document load without it latches `NOT_EMBEDDED` for
 * the lifetime of that WebView document, breaking one-bar (`hostToolbar=1`), phone-layout Desktop
 * Mode, and `hostOpen=message`.
 */
internal fun raftArtifactViewerHasEmbedContract(url: String): Boolean =
    raftArtifactViewerQueryParam(url, "embed") == SharedSettingsEmbedContract &&
        raftArtifactViewerQueryParam(url, "shell") == SharedSettingsEmbedHostShell

/**
 * Whether a parked keep-alive WebView document still carries the host-shell embed contract
 * ([raftArtifactViewerHasEmbedContract]). Defense in depth so an un-embedded document is never
 * reused across opens.
 */
internal fun raftArtifactViewerKeptDocumentHasEmbedContract(kept: RaftWebViewKeptDocument): Boolean {
    val activeUrl = kept.currentUrl.takeUnless { it.isBlank() || it == "about:blank" } ?: kept.src
    return activeUrl.isNotBlank() && raftArtifactViewerHasEmbedContract(activeUrl)
}

/** `hostDesktop` after the page's [action] is applied (null stays null when Desktop Mode is not offered). */
internal fun raftArtifactViewerHostDesktopAfterAction(
    action: RaftArtifactViewerHostAction,
    current: Boolean?,
): Boolean? =
    if (action == RaftArtifactViewerHostAction.DesktopMode && current != null) !current else current

/** Whether the page at [url] says its content loaded (`hostLoaded=1`, [RAFT_ARTIFACT_VIEWER_HOST_LOADED_PARAM]). */
internal fun raftArtifactViewerPageSaysLoaded(url: String): Boolean =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_LOADED_PARAM) == "1"

/** `hostDesktop` as the App writes it: `on`/`off`, null (absent) where Desktop Mode is not offered. */
internal fun raftArtifactViewerHostDesktopValue(desktopMode: Boolean?): String? =
    desktopMode?.let { if (it) "on" else "off" }

/** Whether [url] already says [desktopMode] ([raftArtifactViewerHostDesktopValue]). */
internal fun raftArtifactViewerAddressSaysDesktop(url: String, desktopMode: Boolean?): Boolean =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_DESKTOP_PARAM) == raftArtifactViewerHostDesktopValue(desktopMode)

/** [url] with `hostDesktop` set to [desktopMode] (removed when null); the rest stays as it is. */
internal fun raftArtifactViewerWithHostDesktop(url: String, desktopMode: Boolean?): String {
    val fragment = url.indexOf('#').let { if (it < 0) "" else url.substring(it) }
    val beforeFragment = url.removeSuffix(fragment)
    val path = beforeFragment.substringBefore('?')
    val kept =
        beforeFragment.substringAfter('?', missingDelimiterValue = "")
            .split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') != RAFT_ARTIFACT_VIEWER_HOST_DESKTOP_PARAM }
    val params = kept + listOfNotNull(raftArtifactViewerHostDesktopValue(desktopMode)?.let { "$RAFT_ARTIFACT_VIEWER_HOST_DESKTOP_PARAM=$it" })
    return if (params.isEmpty()) path + fragment else path + "?" + params.joinToString("&") + fragment
}

/**
 * Puts Desktop Mode's state in the page's address (`hostDesktop`, replaced: no history entry, no
 * load) and tells the page (`raft:host-state`). [clearHostAction]: also takes a handled `#host=<name>`
 * off, so the next tap on the same item is a new address.
 */
internal fun raftArtifactViewerHostDesktopScript(webOrigin: String, desktopMode: Boolean?, clearHostAction: Boolean = false): String {
    val param = Json.encodeToString(String.serializer(), RAFT_ARTIFACT_VIEWER_HOST_DESKTOP_PARAM)
    val value = raftArtifactViewerHostDesktopValue(desktopMode)?.let { Json.encodeToString(String.serializer(), it) } ?: "null"
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        var url = new URL(window.location.href);
        var value = $value;
        if (value === null) url.searchParams.delete($param); else url.searchParams.set($param, value);
        if (${clearHostAction} && /^#host=/.test(url.hash) && url.hash !== ${Json.encodeToString(String.serializer(), RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT)}) url.hash = '';
        if (url.href !== window.location.href) window.history.replaceState(window.history.state, '', url.href);
        window.dispatchEvent(new Event('raft:host-state'));
        """.trimIndent(),
    )
}

/**
 * The row's Expand state the App keeps in the page's address (#proj-mobile:#636, agreed with the web owner):
 * `hostExpanded=on|off` in the Artifact column, where the row offers Expand ([RaftArtifactViewerHostAction.RowExpand]);
 * absent where it does not (a page of its own, a row with no other column). Kept live as `hostDesktop` is
 * ([raftArtifactViewerHostExpandedScript]): replaced in place, never a reload, never a reason not to reuse a document.
 */
internal const val RAFT_ARTIFACT_VIEWER_HOST_EXPANDED_PARAM = "hostExpanded"

/** `hostExpanded` as the App writes it: `on`/`off`, null (absent) where the row offers no Expand. */
internal fun raftArtifactViewerHostExpandedValue(expanded: Boolean?): String? =
    expanded?.let { if (it) "on" else "off" }

/** Whether [url] already says [expanded] ([raftArtifactViewerHostExpandedValue]). */
internal fun raftArtifactViewerAddressSaysExpanded(url: String, expanded: Boolean?): Boolean =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_EXPANDED_PARAM) == raftArtifactViewerHostExpandedValue(expanded)

/** [url] with `hostExpanded` set to [expanded] (removed when null); the rest stays as it is. */
internal fun raftArtifactViewerWithHostExpanded(url: String, expanded: Boolean?): String {
    val fragment = url.indexOf('#').let { if (it < 0) "" else url.substring(it) }
    val beforeFragment = url.removeSuffix(fragment)
    val path = beforeFragment.substringBefore('?')
    val kept =
        beforeFragment.substringAfter('?', missingDelimiterValue = "")
            .split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') != RAFT_ARTIFACT_VIEWER_HOST_EXPANDED_PARAM }
    val params = kept + listOfNotNull(raftArtifactViewerHostExpandedValue(expanded)?.let { "$RAFT_ARTIFACT_VIEWER_HOST_EXPANDED_PARAM=$it" })
    return if (params.isEmpty()) path + fragment else path + "?" + params.joinToString("&") + fragment
}

/**
 * Puts the row's Expand state in the page's address (`hostExpanded`, replaced: no history entry, no load; removed when
 * null) and tells the page (`raft:host-state`), as [raftArtifactViewerHostDesktopScript] does Desktop Mode's: on
 * Expand, on Restore (pressed again, Back, another Artifact opened), and where a route dropped it.
 */
internal fun raftArtifactViewerHostExpandedScript(webOrigin: String, expanded: Boolean?): String {
    val param = Json.encodeToString(String.serializer(), RAFT_ARTIFACT_VIEWER_HOST_EXPANDED_PARAM)
    val value = raftArtifactViewerHostExpandedValue(expanded)?.let { Json.encodeToString(String.serializer(), it) } ?: "null"
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        var url = new URL(window.location.href);
        var value = $value;
        if (value === null) url.searchParams.delete($param); else url.searchParams.set($param, value);
        if (url.href !== window.location.href) window.history.replaceState(window.history.state, '', url.href);
        window.dispatchEvent(new Event('raft:host-state'));
        """.trimIndent(),
    )
}

/** Whether [url] already says [hostHead] ([raftArtifactViewerHostHeadOrNull]; null: that it carries none). */
internal fun raftArtifactViewerAddressSaysHostHead(url: String, hostHead: Int?): Boolean =
    raftArtifactViewerQueryParam(url, RAFT_ARTIFACT_VIEWER_HOST_HEAD_PARAM) == raftArtifactViewerHostHeadOrNull(hostHead)?.toString()

/**
 * Puts the head height in the page's address (`hostHead`, replaced: no history entry, no load; removed when null)
 * and tells the page (`raft:host-state`), as [raftArtifactViewerHostDesktopScript] does Desktop Mode's: when the
 * pointer changes while the viewer is open (a mouse used, then a finger), and where a route dropped it. The page
 * reads it as a document starts, so a reload where it is (Android's Desktop Mode) takes the current one.
 */
internal fun raftArtifactViewerHostHeadScript(webOrigin: String, hostHead: Int?): String {
    val param = Json.encodeToString(String.serializer(), RAFT_ARTIFACT_VIEWER_HOST_HEAD_PARAM)
    val value = raftArtifactViewerHostHeadOrNull(hostHead)?.let { Json.encodeToString(String.serializer(), it.toString()) } ?: "null"
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        var url = new URL(window.location.href);
        var value = $value;
        if (value === null) url.searchParams.delete($param); else url.searchParams.set($param, value);
        if (url.href !== window.location.href) window.history.replaceState(window.history.state, '', url.href);
        window.dispatchEvent(new Event('raft:host-state'));
        """.trimIndent(),
    )
}

internal const val RAFT_ARTIFACT_VIEWER_HOST_BACK = "host"

/** The fragment the page writes when its host Back is pressed: the viewer closes. */
internal const val RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT = "#host=close"

private val RaftArtifactViewerEmbedKeys =
    setOf(
        "embed",
        "shell",
        "chrome",
        "back",
        RAFT_ARTIFACT_VIEWER_HOST_MENU_PARAM,
        RAFT_ARTIFACT_VIEWER_HOST_OPEN_PARAM,
        RAFT_ARTIFACT_VIEWER_HOST_TOOLBAR_PARAM,
        RAFT_ARTIFACT_VIEWER_HOST_LOADED_PARAM,
        RAFT_ARTIFACT_VIEWER_HOST_CONVERSATION_PARAM,
        RAFT_ARTIFACT_VIEWER_HOST_HEAD_PARAM,
        RAFT_EMBEDDED_WEB_LANG_PARAM,
    )

/**
 * The embed contract's query, with `hostConversation` when [conversationId] is one ([raftArtifactViewerHostConversationOrNull]),
 * `hostHead` when [hostHead] is one ([raftArtifactViewerHostHeadOrNull]: the Artifact column's) and `lang` when [langTag]
 * is one: the App's UI language ([raftEmbeddedWebLangTag]), which the page's own menus and labels follow (web
 * `resolveLangParamLocale`; without it they follow the WebView's language, English on an English device).
 */
internal fun raftArtifactViewerEmbedQuery(
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    desktopModeOffered: Boolean = true,
    floatWindowOffered: Boolean = true,
    openInNewWindowOffered: Boolean = false,
): String =
    // The row's Expand goes with `hostHead`: both are the Artifact column's alone, so a kept document that latched one
    // latched the other ([RaftArtifactViewerCache.keptDocumentUsable] matches `hostHead`), and none is reloaded for it.
    raftArtifactViewerBaseEmbedQuery(
        desktopModeOffered = desktopModeOffered,
        floatWindowOffered = floatWindowOffered,
        rowExpandOffered = raftArtifactViewerHostHeadOrNull(hostHead) != null,
        openInNewWindowOffered = openInNewWindowOffered,
    ) +
        (raftArtifactViewerHostConversationOrNull(conversationId)?.let { "&$RAFT_ARTIFACT_VIEWER_HOST_CONVERSATION_PARAM=$it" } ?: "") +
        (raftArtifactViewerHostHeadOrNull(hostHead)?.let { "&$RAFT_ARTIFACT_VIEWER_HOST_HEAD_PARAM=$it" } ?: "") +
        (raftEmbeddedWebLangOrNull(langTag)?.let { "&$RAFT_EMBEDDED_WEB_LANG_PARAM=$it" } ?: "")

/**
 * [url] with the embed contract in its query: any `embed`/`shell` already there is replaced and a `chrome` dropped, every
 * other parameter, the path (a pinned `/v/<n>` too) and the fragment stay as they are. `hostConversation` is
 * [conversationId]'s alone (one already there is dropped; none without a conversation), and `hostHead` [hostHead]'s
 * alone (none outside the Artifact column).
 */
internal fun raftArtifactViewerEmbeddedUrl(
    url: String,
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    desktopModeOffered: Boolean = true,
    floatWindowOffered: Boolean = true,
    openInNewWindowOffered: Boolean = false,
): String {
    val fragment = url.indexOf('#').let { if (it < 0) "" else url.substring(it) }
    val beforeFragment = url.removeSuffix(fragment)
    val path = beforeFragment.substringBefore('?')
    val kept =
        beforeFragment.substringAfter('?', missingDelimiterValue = "")
            .split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') !in RaftArtifactViewerEmbedKeys }
    return path + "?" + (kept + raftArtifactViewerEmbedQuery(conversationId, hostHead, langTag, desktopModeOffered, floatWindowOffered, openInNewWindowOffered)).joinToString("&") + fragment
}

/** What the Artifact page's address asks it to open with (slock `artifactPageOpening.ts`). */
internal data class RaftArtifactViewerOpening(
    /** `"comments"`, `"versions"`, or `"files"`; anything else is ignored. */
    val panel: String? = null,
    /** Comment id to land on (`^l?c_[0-9A-Za-z-]{1,80}$`); malformed values are ignored. */
    val commentId: String? = null,
)

private val RaftArtifactViewerAllowedPanels = setOf("comments", "versions", "files")
private val RaftArtifactViewerCommentIdRegex = Regex("^l?c_[0-9A-Za-z-]{1,80}$")

internal fun raftArtifactViewerPanelOrNull(panel: String?): String? =
    panel?.trim()?.lowercase()?.takeIf { it in RaftArtifactViewerAllowedPanels }

internal fun raftArtifactViewerCommentIdOrNull(commentId: String?): String? =
    commentId?.trim()?.takeIf { RaftArtifactViewerCommentIdRegex.matches(it) }

internal fun RaftArtifactViewerOpening?.normalizedOrNull(): RaftArtifactViewerOpening? {
    val raw = this ?: return null
    val panel = raftArtifactViewerPanelOrNull(raw.panel)
    val commentId = raftArtifactViewerCommentIdOrNull(raw.commentId)
    if (panel == null && commentId == null) return null
    return RaftArtifactViewerOpening(panel = panel ?: "comments", commentId = commentId)
}

internal fun raftArtifactViewerOpeningQuery(opening: RaftArtifactViewerOpening?): String {
    val clean = opening.normalizedOrNull() ?: return ""
    return buildString {
        clean.panel?.let { append("&panel=").append(it) }
        clean.commentId?.let { append("&comment=").append(it) }
    }
}

/** Opens [panel] (`#panel=comments|versions|files`) in an already-loaded kept Artifact document without reload. */
internal fun raftArtifactViewerOpenPanelScript(webOrigin: String, panel: String): String {
    val cleanPanel = raftArtifactViewerPanelOrNull(panel) ?: return ""
    val hash = Json.encodeToString(String.serializer(), "#panel=$cleanPanel")
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        var nextHash = $hash;
        if (window.location.hash !== nextHash) {
          window.location.hash = nextHash;
        }
        """.trimIndent(),
    )
}

/**
 * What the viewer's WebView loads: [raftArtifactViewerPageUrl] under the App's title bar, naming the
 * conversation it was opened from ([conversationId]; null: none, e.g. Artifacts home or a link from outside)
 * and, in the Artifact column, the head its toolbar lines up with ([hostHead]; null: a page of its own).
 */
internal fun raftArtifactViewerEmbeddedPageUrl(
    webBaseUrl: String,
    target: ArtifactLinkTarget,
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    opening: RaftArtifactViewerOpening? = null,
    /** Whether Desktop Mode is offered where it opens: `hostMenu` names it only then ([raftArtifactViewerHostMenu]). */
    desktopModeOffered: Boolean = true,
    /** Whether the float window is offered where it opens: `hostMenu` names it only then ([raftArtifactViewerHostMenu]). */
    floatWindowOffered: Boolean = true,
    /** Whether "Open in new window" is offered where it opens: `hostMenu` names it only then ([raftArtifactViewerHostMenu]). */
    openInNewWindowOffered: Boolean = false,
): String =
    raftArtifactViewerEmbeddedUrl(
        raftArtifactViewerPageUrl(webBaseUrl, target),
        conversationId,
        hostHead,
        langTag,
        desktopModeOffered,
        floatWindowOffered,
        openInNewWindowOffered,
    ) +
        raftArtifactViewerOpeningQuery(opening)

/**
 * The page a prewarmed WebView boots: the canonical link's route with no Artifact (an address the
 * web reads as no Artifact, so it locates nothing, reads nothing and moves no read position), so
 * the web app, its session and the viewer's code are ready when an Artifact is opened. It carries
 * the embed contract: the web latches it from this first address, so the Artifact this document
 * later routes to is drawn without its own header too, and with the conversation and the head
 * height ([hostHead]) of the viewer the warm document is meant for.
 */
internal fun raftArtifactViewerWarmUrl(
    webBaseUrl: String,
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    desktopModeOffered: Boolean = true,
    floatWindowOffered: Boolean = true,
    openInNewWindowOffered: Boolean = false,
): String =
    raftArtifactViewerEmbeddedUrl(
        webBaseUrl.trim().trimEnd('/') + "/artifacts/" + RAFT_ARTIFACT_VIEWER_WARM_SEGMENT,
        conversationId,
        hostHead,
        langTag,
        desktopModeOffered,
        floatWindowOffered,
        openInNewWindowOffered,
    )

internal const val RAFT_ARTIFACT_VIEWER_WARM_SEGMENT = "raft-app-warm"

/**
 * Wraps [body] so it runs only in a top-level document of [webOrigin] (Tenny's rule 1): whatever
 * frame or origin a platform hands it to, the content domain never gets the session.
 */
internal fun raftArtifactViewerGuardedScript(webOrigin: String, body: String): String {
    val origin = Json.encodeToString(String.serializer(), webOrigin)
    return """
        (function() {
          try {
            if (window.top !== window || window.location.origin !== $origin) return;
            $body
          } catch (error) {}
        })();
    """.trimIndent()
}

/**
 * Client-side navigation of a kept (already booted) web viewer document to [target]: the web app
 * routes with React Router's BrowserRouter, which follows `popstate`. The session is written again
 * first (the kept document may have been booted with an older access token).
 */
internal fun raftArtifactViewerNavigateScript(
    webOrigin: String,
    sessionWrites: String,
    target: ArtifactLinkTarget,
    conversationId: String? = null,
    hostHead: Int? = null,
    langTag: String? = null,
    opening: RaftArtifactViewerOpening? = null,
    /** The `hostMenu` the kept document latched ([raftArtifactViewerHostMenu]): the address names the same one. */
    desktopModeOffered: Boolean = true,
    floatWindowOffered: Boolean = true,
    openInNewWindowOffered: Boolean = false,
): String {
    val cleanOpening = opening.normalizedOrNull()
    val path = Json.encodeToString(String.serializer(), raftArtifactViewerPagePath(target))
    // The address keeps the embed contract (the web's keeper would put it back; this saves a write). The kept
    // document latched its conversation and head height when it booted: only one booted with [conversationId] and
    // [hostHead] is routed ([RaftArtifactViewerCache.keptDocumentUsable]), so the address names the same ones.
    val address =
        Json.encodeToString(
            String.serializer(),
            raftArtifactViewerPagePath(target) + "?" +
                raftArtifactViewerEmbedQuery(conversationId, hostHead, langTag, desktopModeOffered, floatWindowOffered, openInNewWindowOffered) +
                raftArtifactViewerOpeningQuery(cleanOpening),
        )
    val samePathPanelClause =
        cleanOpening?.panel?.let { panel ->
            val hash = Json.encodeToString(String.serializer(), "#panel=$panel")
            """
            else if (window.location.hash !== $hash) {
              window.location.hash = $hash;
            }
            """.trimIndent()
        }.orEmpty()
    return raftArtifactViewerGuardedScript(
        webOrigin,
        """
        $sessionWrites;
        var path = $path;
        if (window.location.pathname !== path) {
          var previous = window.history.state || {};
          var index = typeof previous.idx === 'number' ? previous.idx + 1 : 0;
          window.history.pushState({usr: null, key: Math.random().toString(36).slice(2, 10), idx: index}, '', $address);
          window.dispatchEvent(new PopStateEvent('popstate', {state: window.history.state}));
        } $samePathPanelClause
        """.trimIndent(),
    )
}

/**
 * System Back while the page has history of its own (#proj-workspace:#512, slock#18756: the page's
 * full-screen table pushes an entry on open and closes on `popstate`): the page goes back one entry,
 * same-document entries included. Asked only past the entry this session started on
 * ([raftArtifactViewerSystemBackGoesBackInPage]).
 */
internal fun raftArtifactViewerHistoryBackScript(webOrigin: String): String =
    raftArtifactViewerGuardedScript(webOrigin, "window.history.back();")

/**
 * Whether system Back goes back in the page ([raftArtifactViewerHistoryBackScript]) instead of
 * closing the viewer: only while the page is up and routed ([pageReady]), and only while the
 * WebView's current back-forward entry ([historyIndex], [build.raft.app.RaftWebViewNavigationState.historyIndex])
 * is past the one this viewer session started on ([anchorIndex]). The anchor is the WebView's own
 * index, not anything in the page's `history.state` (the web app's router rewrites that on its
 * own replaces), so Back never walks into what a kept document showed before this session (the
 * warm route, an earlier Artifact). Unknown index or anchor (-1): close.
 */
internal fun raftArtifactViewerSystemBackGoesBackInPage(historyIndex: Int, anchorIndex: Int, pageReady: Boolean): Boolean =
    pageReady && anchorIndex >= 0 && historyIndex > anchorIndex

internal sealed interface RaftArtifactViewerBlockedTarget {
    /** Off the web origin, or a web page that is not an Artifact or a message: the system browser. */
    data class SystemBrowser(val url: String) : RaftArtifactViewerBlockedTarget

    /** A file the page saves, which the WebView cannot save. */
    data object Download : RaftArtifactViewerBlockedTarget

    /**
     * A Raft link the app opens itself, over the viewer, which stays (the web opens a page's link in
     * a new tab, its viewer still there): a conversation, message or task link, a join or invite link,
     * on any of Raft's own origins ([raftOwnLinkRoute]). Through [RaftMessageLinkIngress], as from outside.
     */
    data class OpenMessage(val url: String) : RaftArtifactViewerBlockedTarget

    /** Another Artifact's page: opened in the in-app viewer. */
    data class OpenArtifact(val target: ArtifactLinkTarget) : RaftArtifactViewerBlockedTarget

    /**
     * A same-origin Raft web page without a native screen: opened in the authenticated in-app
     * WebView ([SettingsWebViewSurface.WebPage], #proj-mobile:#204).
     */
    data class RaftWebPage(val url: String) : RaftArtifactViewerBlockedTarget

    data object Ignore : RaftArtifactViewerBlockedTarget
}

/**
 * Where an address the WebView did not load goes: a top-level navigation the origin lock refused,
 * or a new window the page asked for (`target=_blank`, `window.open`: Open in new page, Ask AI's
 * links). Routed like any link: off the web origin, the system browser (never the signed-in
 * WebView); on it, this Artifact stays as it is, another Artifact opens in the in-app viewer, a
 * message natively, any other page in the browser. A `blob:` address, or one of the web's API
 * (`/api/…`), is a file the page saves (the web's Download / Download all and the Files panel's rows
 * save through a `blob:` link), which the WebView cannot save. Anything else (blank, other schemes)
 * is dropped.
 */
internal fun raftArtifactViewerBlockedNavigationTarget(
    url: String,
    webOrigin: String,
    artifactId: String,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
    blockAppStoreBilling: Boolean = raftPlatformFollowsAppStoreBillingRules(),
): RaftArtifactViewerBlockedTarget {
    if (url.trim().startsWith("blob:", ignoreCase = true)) return RaftArtifactViewerBlockedTarget.Download
    val origin = raftWebOriginOf(url) ?: return RaftArtifactViewerBlockedTarget.Ignore
    if (origin != raftWebOriginOf(webOrigin)) {
        // Another of Raft's own origins (production's other host, the client config's `appHosts`):
        // still a Raft link, opened in the app as on the web origin. Any other origin: the browser.
        return when (val route = raftOwnLinkRoute(url, webOrigin, appHosts)) {
            is RaftOwnLinkRoute.Conversation,
            is RaftOwnLinkRoute.ServerJoin,
            is RaftOwnLinkRoute.ExternalInvite,
            is RaftOwnLinkRoute.SendPrompt,
            is RaftOwnLinkRoute.DataExport,
            is RaftOwnLinkRoute.AgentDm,
            is RaftOwnLinkRoute.SetupDialog,
            RaftOwnLinkRoute.ServerPicker -> RaftArtifactViewerBlockedTarget.OpenMessage(url)
            is RaftOwnLinkRoute.Artifact ->
                if (artifactCanonicalId(route.target.id) == artifactCanonicalId(artifactId)) {
                    RaftArtifactViewerBlockedTarget.Ignore
                } else {
                    RaftArtifactViewerBlockedTarget.OpenArtifact(route.target)
                }
            is RaftOwnLinkRoute.WebPage, null -> RaftArtifactViewerBlockedTarget.SystemBrowser(url)
        }
    }
    val path = url.substringAfter("://").let { rest -> rest.indexOf('/').let { if (it < 0) "/" else rest.substring(it) } }
    if (path.startsWith("/api/")) return RaftArtifactViewerBlockedTarget.Download
    fun sameOriginWebTarget(targetUrl: String): RaftArtifactViewerBlockedTarget =
        if (
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = targetUrl,
                activeWebBaseUrl = webOrigin,
                embedHostShell = false,
                blockAppStoreBilling = blockAppStoreBilling,
            ) != null
        ) {
            RaftArtifactViewerBlockedTarget.RaftWebPage(targetUrl)
        } else {
            RaftArtifactViewerBlockedTarget.SystemBrowser(targetUrl)
        }
    // The web's task panel (`task=`): its web page, authenticated on the active origin.
    if (raftOwnLinkRoute(url, webOrigin, appHosts) == RaftOwnLinkRoute.WebPage(RaftOwnLinkWebPageReason.TaskPanel)) {
        return sameOriginWebTarget(url)
    }
    return when (val navigation = raftArtifactViewerNavigation(url, webOrigin, artifactId, appHosts)) {
        is RaftArtifactViewerNavigation.Stay -> RaftArtifactViewerBlockedTarget.Ignore
        is RaftArtifactViewerNavigation.OpenMessage -> RaftArtifactViewerBlockedTarget.OpenMessage(navigation.url)
        is RaftArtifactViewerNavigation.OpenArtifact -> RaftArtifactViewerBlockedTarget.OpenArtifact(navigation.target)
        else -> sameOriginWebTarget(url)
    }
}

/**
 * Whether a new top-level document of the viewer's WebView (a full load the page started, never its
 * own client-side routing) is a link to route instead of loading it in the viewer: a Raft link the app
 * opens itself ([RaftArtifactViewerBlockedTarget.OpenMessage]), another Artifact
 * ([RaftArtifactViewerBlockedTarget.OpenArtifact] — e.g. a bare `<a href="/artifacts/…">` in "Linked
 * from", which would reload without the embed contract and latch `NOT_EMBEDDED` for the document's
 * lifetime), an un-embedded full reload of this same Artifact, or a page of a server (`/s/<slug>/<page>`)
 * the app has no screen for (its web page, authenticated in-app on the active origin or in the browser
 * otherwise). Client-side switches (`history.pushState` from the page's title menu or version picker)
 * never enter this hook. The sign-in pages (`/`, `/login`: the page signing itself out), an embedded
 * load of this Artifact, and the server's own page (`/s/<slug>`) load as before.
 */
internal fun raftArtifactViewerRoutesDocumentAsLink(
    url: String,
    webOrigin: String,
    artifactId: String,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
    blockAppStoreBilling: Boolean = raftPlatformFollowsAppStoreBillingRules(),
): Boolean {
    if (blockAppStoreBilling && raftUrlIsAppStoreRestrictedPurchaseUrl(url, webOrigin, appHosts)) {
        return true
    }
    return when (
        val routed =
            raftArtifactViewerBlockedNavigationTarget(
                url = url,
                webOrigin = webOrigin,
                artifactId = artifactId,
                appHosts = appHosts,
                blockAppStoreBilling = blockAppStoreBilling,
            )
    ) {
        is RaftArtifactViewerBlockedTarget.OpenMessage,
        is RaftArtifactViewerBlockedTarget.OpenArtifact -> true
        is RaftArtifactViewerBlockedTarget.RaftWebPage ->
            raftOwnLinkRoute(routed.url, webOrigin, appHosts) is RaftOwnLinkRoute.WebPage &&
                raftOwnWebLinkPath(routed.url, webOrigin, appHosts)?.path.orEmpty()
                    .split('/').filter(String::isNotEmpty).let { it.size >= 3 && it[0] == "s" }
        is RaftArtifactViewerBlockedTarget.SystemBrowser ->
            raftOwnLinkRoute(routed.url, webOrigin, appHosts) is RaftOwnLinkRoute.WebPage &&
                raftOwnWebLinkPath(routed.url, webOrigin, appHosts)?.path.orEmpty()
                    .split('/').filter(String::isNotEmpty).let { it.size >= 3 && it[0] == "s" }
        RaftArtifactViewerBlockedTarget.Ignore ->
            raftArtifactViewerNavigation(url, webOrigin, artifactId, appHosts) is RaftArtifactViewerNavigation.Stay &&
                !raftArtifactViewerHasEmbedContract(url)
        RaftArtifactViewerBlockedTarget.Download -> false
    }
}

/**
 * Where a top-level address of the viewer's WebView takes the viewer. Under the embed contract the
 * page is the Artifact alone: its address is `/artifacts/<id>` (or `/v/<n>`, a version picked in
 * its ⋯); anything else the web app routes to (its original message, the server after a Delete)
 * is not shown under the Artifact's title bar.
 */
internal sealed interface RaftArtifactViewerNavigation {
    /**
     * Still this Artifact; [version] is the one in the address (null: the latest). [shown]: the
     * `shown=<n>` the page adds (replaced, not pushed) when it read the latest again in place
     * (slock #12043; host-shell embed, unpinned only); null when absent or malformed.
     */
    data class Stay(val version: Int?, val shown: Int? = null) : RaftArtifactViewerNavigation

    /**
     * A Raft link the app opens itself (the Artifact's original message; a conversation, join or invite
     * link the page opened in place): close the viewer, open it natively.
     */
    data class OpenMessage(val url: String) : RaftArtifactViewerNavigation

    /** Off the web origin: the system browser (never in the signed-in WebView). */
    data class SystemBrowser(val url: String) : RaftArtifactViewerNavigation

    /** Another Artifact's page: close the viewer, open that one in the in-app viewer. */
    data class OpenArtifact(val target: ArtifactLinkTarget) : RaftArtifactViewerNavigation

    /** Anywhere else in the web app: close the viewer. */
    data object Close : RaftArtifactViewerNavigation

    /** Not a page (blank, another scheme): nothing to do. */
    data object Ignore : RaftArtifactViewerNavigation
}

/**
 * [url] (a top-level address of the viewer's WebView showing [artifactId]) as a
 * [RaftArtifactViewerNavigation]. A message link is one [parseRaftMessageLink] takes on [webOrigin].
 */
internal fun raftArtifactViewerNavigation(
    url: String,
    webOrigin: String,
    artifactId: String,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftArtifactViewerNavigation {
    val origin = raftWebOriginOf(url) ?: return RaftArtifactViewerNavigation.Ignore
    if (origin != raftWebOriginOf(webOrigin)) return RaftArtifactViewerNavigation.SystemBrowser(url)
    // The page's own Back (`back=host`): it asks the App to close the viewer.
    if (raftArtifactViewerAsksHostClose(url)) return RaftArtifactViewerNavigation.Close
    val pathAndQuery = url.substringAfter("://").let { rest ->
        val start = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (start < 0) "/" else rest.substring(start).substringBefore('#')
    }
    val path = if (pathAndQuery.startsWith('/')) pathAndQuery.substringBefore('?') else "/"
    val segments = path.split('/').filter { it.isNotEmpty() }
    // `/artifacts/<id>[/v/<n>]`, or the same under a server (`/s/<slug>/artifacts/…`).
    val artifact = if (segments.size >= 2 && segments[0] == "s") segments.drop(2) else segments
    // Either id form: the web writes the short id when a version is picked (slock `artifactPagePath`).
    val shown = artifact.getOrNull(1)?.let(::artifactCanonicalId)
    if (artifact.firstOrNull() == "artifacts" && shown == artifactCanonicalId(artifactId)) {
        // `shown` never decides staying or leaving: only the path does.
        val shownParam = artifactShownParam(pathAndQuery.substringAfter('?', ""))
        when (artifact.size) {
            2 -> return RaftArtifactViewerNavigation.Stay(null, shownParam)
            4 -> if (artifact[2] == "v") artifact[3].toIntOrNull()?.takeIf { it > 0 }?.let { return RaftArtifactViewerNavigation.Stay(it, shownParam) }
        }
    }
    val otherId = artifact.getOrNull(1)?.takeIf { artifact.firstOrNull() == "artifacts" && it != artifactId }?.let(::artifactIdOrNull)
    if (otherId != null && artifactCanonicalId(otherId) != artifactCanonicalId(artifactId)) {
        when (artifact.size) {
            2 -> return RaftArtifactViewerNavigation.OpenArtifact(ArtifactLinkTarget(otherId))
            4 -> if (artifact[2] == "v") artifact[3].toIntOrNull()?.takeIf { it > 0 }?.let { return RaftArtifactViewerNavigation.OpenArtifact(ArtifactLinkTarget(otherId, it)) }
        }
    }
    if (parseRaftMessageLink(url, configuredWebUrl = webOrigin, appHosts = appHosts) != null) return RaftArtifactViewerNavigation.OpenMessage(url)
    // A join, invite, or data-export link the page opened in place: its page in the app, never lost with the viewer.
    when (raftOwnLinkRoute(url, webOrigin, appHosts)) {
        is RaftOwnLinkRoute.ServerJoin,
        is RaftOwnLinkRoute.ExternalInvite,
        is RaftOwnLinkRoute.SendPrompt,
        is RaftOwnLinkRoute.DataExport,
        is RaftOwnLinkRoute.AgentDm -> return RaftArtifactViewerNavigation.OpenMessage(url)
        else -> Unit
    }
    return RaftArtifactViewerNavigation.Close
}

/** Whether [url] carries the page's own Back (`#host=close`, [RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT]). */
internal fun raftArtifactViewerAsksHostClose(url: String): Boolean =
    url.substringAfter('#', "") == RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT.removePrefix("#")

/**
 * Strips the page's own Back fragment (`#host=close`, [RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT]) from
 * [url], leaving every other fragment untouched. Keeps a parked Artifact document reusable after
 * the user tapped the page's top-left Back arrow without re-triggering close on next open.
 */
internal fun raftArtifactViewerStripCloseFragment(url: String): String =
    if (raftArtifactViewerAsksHostClose(url)) url.substringBefore('#') else url

/**
 * Whether [url] is the page's own Back (`#host=close`) while the document is still on [artifactId]
 * (not an off-Artifact route such as `/#host=close`). Only then may the viewer close while keeping
 * the parked WebView slot warm in multi-slot keep-alive.
 */
internal fun raftArtifactViewerIsHostCloseOnArtifact(
    url: String,
    webOrigin: String,
    artifactId: String,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): Boolean =
    raftArtifactViewerAsksHostClose(url) &&
        raftArtifactViewerNavigation(raftArtifactViewerStripCloseFragment(url), webOrigin, artifactId, appHosts) is RaftArtifactViewerNavigation.Stay

/**
 * The Artifact the page moved to in place, which the viewer then shows (its title, Open in Browser,
 * the kept document), or null when [navigation] is handled through the host leave path instead.
 *
 * - Full-screen viewers ([inColumn] == false): any in-page client-side move to `/artifacts/<id>` —
 *   whether from a conversation's title menu (`hostConversation`, botiverse/slock #15103) or from a
 *   Feed Artifact row opened via the Artifacts list, Activity, or a deep link (`useOpenArtifactPath`,
 *   botiverse/slock #19730) — switches in place without waiting for `hostLoaded=1` so system Back
 *   (Android back key/gesture and iOS edge swipe via [RaftArtifactViewerSystemBack.canGoBackInPage])
 *   returns to the previous Artifact before closing, while the top-left Back (`#host=close`) still
 *   closes the viewer in one step (#wg-mobile-sync:#586).
 * - Wide split columns ([inColumn] == true): only conversation-backed columns ([conversationId]
 *   present) switch in place. Conversationless split columns (wide Artifacts Home and Activity)
 *   route through the host column (`openRaftArtifactViewerPage`) so the left list selection, desktop
 *   back/forward history, and window-narrowing promotion stay in sync with the shown Artifact.
 */
internal fun raftArtifactViewerSwitchesInPlace(
    navigation: RaftArtifactViewerNavigation,
    conversationId: String?,
    inColumn: Boolean = false,
): ArtifactLinkTarget? =
    (navigation as? RaftArtifactViewerNavigation.OpenArtifact)?.target?.takeIf {
        !inColumn || raftArtifactViewerHostConversationOrNull(conversationId) != null
    }

/** What the viewer does when its page's address leaves the Artifact. */
internal enum class RaftArtifactViewerLeaveAction {
    /** Close the viewer (and open the message / other Artifact the address is). */
    Leave,

    /** Drop the kept document and load the Artifact's page once in a new WebView. */
    ReloadFresh,

    /**
     * The page signed itself out ([raftArtifactViewerIsSessionLoss]): refresh the App's token and
     * open the Artifact's page again in a new WebView ([RaftArtifactViewerSessionRecoveryGuard]).
     */
    RecoverSession,

    /** Signed out again too soon after a recovery: the Unavailable state (with Close), never a silent close. */
    SessionLost,
}

/** How soon after a kept document is shown again its own wander off reads as the document's, not the user's. */
internal const val RAFT_ARTIFACT_VIEWER_KEPT_SELF_NAVIGATION_WINDOW_MS = 5_000L

/** At most one session recovery reload in this long (#300): a page that signs out again sooner stays out. */
internal const val RAFT_ARTIFACT_VIEWER_SESSION_RECOVERY_WINDOW_MS = 60_000L

/**
 * The web sign-in paths (botiverse/slock `packages/web/src/pages/landingPages.ts` `SIGN_IN_PATHS`:
 * `/` and `/login`). A web client whose request is refused and that cannot refresh (the viewer's
 * page holds no refresh token) signs out with `window.location.href = "/"` (slock
 * `packages/web/src/api/client.ts` `clearAuthAndRedirect`), which a signed-out boot shows as `/login`.
 */
private val RaftArtifactViewerSignInPaths = setOf("/", "/login")

/**
 * Whether [url] is the page signing itself out: a web sign-in path ([RaftArtifactViewerSignInPaths])
 * without the page's own Back (`#host=close`), which closes the viewer as before.
 */
internal fun raftArtifactViewerIsSessionLoss(url: String): Boolean {
    if (raftArtifactViewerAsksHostClose(url)) return false
    val rest = url.substringAfter("://", "")
    if (rest.isEmpty()) return false
    val start = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val path = if (start < 0) "/" else rest.substring(start).substringBefore('#').substringBefore('?').ifEmpty { "/" }
    return path.trimEnd('/').ifEmpty { "/" } in RaftArtifactViewerSignInPaths
}

/**
 * A push of a new token into the page this recent backs a sign-out ([raftArtifactViewerSessionLossEvident]):
 * a request the page sent just before it carried the old one.
 */
internal const val RAFT_ARTIFACT_VIEWER_SESSION_LOSS_RECENT_PUSH_MS = 5_000L

/**
 * Whether a move to a sign-in path is backed by evidence that the page lost its session, rather
 * than a home or logo link inside the Artifact: the token the page holds is expired or inside the
 * refresh lead ([pageTokenRemainingMs], [SettingsWebViewTokenClock]; null: unknown), the page still
 * holds an older token than the App's ([pageHoldsStaleToken]: the push has not reached it), or a new
 * token was pushed into it in the last [RAFT_ARTIFACT_VIEWER_SESSION_LOSS_RECENT_PUSH_MS]
 * ([sincePageTokenPushMs]; null: none since it loaded). A scheduled refresh alone is no evidence:
 * once the page holds the new token, a root link closes as before.
 */
internal fun raftArtifactViewerSessionLossEvident(
    pageTokenRemainingMs: Long?,
    pageHoldsStaleToken: Boolean,
    sincePageTokenPushMs: Long?,
    leadMs: Long = SETTINGS_WEBVIEW_REFRESH_LEAD_MS,
): Boolean =
    (pageTokenRemainingMs != null && pageTokenRemainingMs <= leadMs) ||
        pageHoldsStaleToken ||
        (sincePageTokenPushMs != null && sincePageTokenPushMs in 0..RAFT_ARTIFACT_VIEWER_SESSION_LOSS_RECENT_PUSH_MS)

/**
 * Which token the viewer's page holds (#4828 review): the one its document loaded with (the injected
 * session, or the navigate script's), then each one the token sync pushed into it. Not the App's
 * current token, which may be newer than the page's until the push lands. Each is noted on [clock]
 * as it reaches the page, so its age is known without trusting the device clock.
 */
internal class RaftArtifactViewerPageTokenTracker(
    initialToken: String,
    private val clock: SettingsWebViewTokenClock,
    nowMs: Long,
) {
    var pageToken: String = initialToken
        private set
    private var pushedAtMs: Long? = null

    init {
        clock.noteSeen(initialToken, nowMs)
    }

    /** A document loaded (or was routed) with [token] written into it. */
    fun onDocumentLoaded(token: String, nowMs: Long) {
        clock.noteSeen(token, nowMs)
        pageToken = token
        pushedAtMs = null
    }

    /** The token sync pushed [token] into the shown document at [nowMs]. */
    fun onPushed(token: String, nowMs: Long) {
        clock.noteSeen(token, nowMs)
        pageToken = token
        pushedAtMs = nowMs
    }

    /** [raftArtifactViewerSessionLossEvident] for the page now, the App holding [currentToken]. */
    fun sessionLossEvident(currentToken: String, nowMs: Long): Boolean =
        raftArtifactViewerSessionLossEvident(
            pageTokenRemainingMs = clock.remainingMillis(pageToken, nowMs),
            pageHoldsStaleToken = pageToken != currentToken,
            sincePageTokenPushMs = pushedAtMs?.let { nowMs - it },
        )
}

/**
 * Loop guard for the session recovery reload: at most one per [windowMs]. A page that signs out
 * again within it is not reloaded again (the viewer shows Unavailable with Close).
 */
internal class RaftArtifactViewerSessionRecoveryGuard(
    private val windowMs: Long = RAFT_ARTIFACT_VIEWER_SESSION_RECOVERY_WINDOW_MS,
) {
    private var lastAdmittedAtMs: Long? = null

    fun available(nowMs: Long): Boolean = lastAdmittedAtMs.let { it == null || nowMs - it >= windowMs }

    /** Records a reload at [nowMs]; false (nothing recorded) when one was made within the window. */
    fun admit(nowMs: Long): Boolean {
        if (!available(nowMs)) return false
        lastAdmittedAtMs = nowMs
        return true
    }
}

/**
 * The page signing itself out (#300: [raftArtifactViewerIsSessionLoss], its access token expired
 * and it cannot refresh) is recovered, not taken for a close, when [sessionLossEvident]
 * ([raftArtifactViewerSessionLossEvident]; else it is a link to the web root, handled as before):
 * [RaftArtifactViewerLeaveAction.RecoverSession] while [sessionRecoveryAvailable]
 * ([RaftArtifactViewerSessionRecoveryGuard]), else [RaftArtifactViewerLeaveAction.SessionLost]. Otherwise a reused kept document that, right after it
 * is shown again, routes itself somewhere that is no Artifact or message
 * ([RaftArtifactViewerNavigation.Close] that is not the page's own Back, `#host=close`) did not do it
 * for the user (Hands dd109a01: the viewer closed 0.8 s after it opened). The viewer then loads the
 * Artifact once in a fresh WebView ([reloadAvailable]: one per open) instead of closing; a fresh
 * document that leaves again, or the page's own Back, closes it.
 */
internal fun raftArtifactViewerLeaveAction(
    navigation: RaftArtifactViewerNavigation,
    url: String,
    reusedKept: Boolean,
    sinceShownMs: Long,
    reloadAvailable: Boolean,
    sessionLossEvident: Boolean = false,
    sessionRecoveryAvailable: Boolean = true,
): RaftArtifactViewerLeaveAction =
    if (navigation == RaftArtifactViewerNavigation.Close && sessionLossEvident && raftArtifactViewerIsSessionLoss(url)) {
        if (sessionRecoveryAvailable) RaftArtifactViewerLeaveAction.RecoverSession else RaftArtifactViewerLeaveAction.SessionLost
    } else if (
        navigation == RaftArtifactViewerNavigation.Close && reusedKept && reloadAvailable &&
        !raftArtifactViewerAsksHostClose(url) && sinceShownMs in 0..RAFT_ARTIFACT_VIEWER_KEPT_SELF_NAVIGATION_WINDOW_MS
    ) {
        RaftArtifactViewerLeaveAction.ReloadFresh
    } else {
        RaftArtifactViewerLeaveAction.Leave
    }

/**
 * Whether a renderer / web content process termination (`onRenderProcessGone` /
 * `webViewWebContentProcessDidTerminate`) should route through session recovery (refreshing the
 * access token BEFORE mounting a fresh WebView) instead of letting the platform immediately rebuild
 * with the old injected session token (#proj-mobile:#526 / #triage:#755).
 *
 * Returns false once the 60 s recovery guard is exhausted so a memory-pressure renderer kill still
 * falls back to normal platform rebuild rather than forcing the Unavailable screen.
 */
internal fun raftArtifactViewerShouldRecoverOnContentProcessGone(
    sessionLossEvident: Boolean,
    sessionRecoveryAvailable: Boolean,
): Boolean = sessionLossEvident && sessionRecoveryAvailable

/**
 * Whether an address callback should evaluate [raftArtifactViewerLeaveAction] before the viewer
 * has been armed by a [RaftArtifactViewerNavigation.Stay] on this Artifact: true only when the
 * page landed on a sign-in path (`/`, `/login`) with evidence of session loss (e.g. a freshly
 * booted, rebuilt, or stale prewarm document redirecting straight to `/` before committing the
 * Artifact route).
 */
internal fun raftArtifactViewerShouldHandleLeaveAddress(
    armed: Boolean,
    navigation: RaftArtifactViewerNavigation,
    url: String,
    sessionLossEvident: Boolean,
): Boolean =
    armed || (navigation == RaftArtifactViewerNavigation.Close && sessionLossEvident && raftArtifactViewerIsSessionLoss(url))

/**
 * Only the first mount (`retry == 0`) uses the lock-free Frame-1 [initialSession] snapshot; any
 * retry or session-recovery remount (`retry > 0`) passes `null` so the new WebView waits for the
 * canonical refreshed session from `authStore.readSession()` instead of booting with a frozen
 * expired token (#proj-mobile:#526 / #triage:#755).
 */
internal fun raftArtifactViewerInitialSessionForRetry(
    initialSession: build.raft.app.data.StoredAuthSession?,
    retry: Int,
): build.raft.app.data.StoredAuthSession? = if (retry == 0) initialSession else null

/**
 * Where an address goes, for the viewer's logs: its path only (no query, no fragment: nothing
 * secret a query may carry), or `#host=close` for the page's own Back.
 */
internal fun raftArtifactViewerLogDestination(url: String): String {
    if (raftArtifactViewerAsksHostClose(url)) return RAFT_ARTIFACT_VIEWER_CLOSE_FRAGMENT
    val rest = url.substringAfter("://", "")
    val start = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val path = if (start < 0) "/" else rest.substring(start).substringBefore('#').substringBefore('?')
    return path.filter { it.isLetterOrDigit() || it in "/-_." }.take(96).ifEmpty { "/" }
}

/** The positive integer value of the first `shown` query parameter in [query], else null. */
private fun artifactShownParam(query: String): Int? =
    query.split('&').firstOrNull { it.substringBefore('=') == "shown" }
        ?.substringAfter('=', "")?.toIntOrNull()?.takeIf { it > 0 }

/**
 * The version the native header shows, once the page has an address: the pinned one (`/v/<n>`),
 * else the one the page says it shows (`shown=<n>`, added when View latest on the latest read it
 * again in place, slock #12043), else the latest as last read. Before any address: the opener's
 * card or the cached header.
 */
internal fun raftArtifactViewerShownVersion(
    addressed: RaftArtifactViewerNavigation.Stay?,
    latestVersion: Int?,
    headerVersion: Int?,
): Int? = addressed?.let { it.version ?: it.shown ?: latestVersion } ?: headerVersion

/**
 * Whether the page moving to [next] needs the latest version read again: from a pinned version to
 * the latest (View latest on a pinned version, Back to Latest), where the latest may have been
 * published after the viewer opened.
 */
internal fun raftArtifactViewerRereadsLatest(
    previous: RaftArtifactViewerNavigation.Stay?,
    next: RaftArtifactViewerNavigation.Stay,
): Boolean = previous?.version != null && next.version == null

/** Chromium major version that first handles `ime()` insets natively inside WebView (`visualViewport`). */
internal const val RAFT_ANDROID_WEBVIEW_NATIVE_IME_MIN_CHROMIUM = 139

/** Chromium major version that handles both `ime()` and `systemBars()` (`env(safe-area-inset-*)`) on all WebViews. */
internal const val RAFT_ANDROID_WEBVIEW_NATIVE_SYSTEM_BARS_MIN_CHROMIUM = 144

/**
 * Selects the Android `WindowInsets` handoff mode for the Artifact viewer WebView based on the
 * device's system Chromium WebView major version (`android_webview/docs/insets.md`):
 * - M144+: WebView handles `ime()` and bottom `systemBars()` / `displayCutout()` natively.
 * - M139-M143: WebView handles `ime()` natively; host applies static bottom navigation-bar padding.
 * - < M139 or unknown: legacy host padding (`maxOf(ime, navigationBar)`), WebView zeroes all insets.
 */
internal fun raftAndroidWebViewInsetPolicy(chromiumMajorVersion: Int?): WebContainerAndroidInsetMode =
    when {
        chromiumMajorVersion == null || chromiumMajorVersion < RAFT_ANDROID_WEBVIEW_NATIVE_IME_MIN_CHROMIUM ->
            WebContainerAndroidInsetMode.HostHandled
        chromiumMajorVersion < RAFT_ANDROID_WEBVIEW_NATIVE_SYSTEM_BARS_MIN_CHROMIUM ->
            WebContainerAndroidInsetMode.NativeImeHostNavBar
        else -> WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars
    }

/**
 * The bottom padding of the viewer's WebView, in px. Where the host pads the WebView
 * ([hostPadsWebView]: Android), the padding follows [androidInsetMode]:
 * - [WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars] (M144+): `0` — Chromium handles
 *   both the keyboard (`window.visualViewport`) and bottom `env(safe-area-inset-bottom)`.
 * - [WebContainerAndroidInsetMode.NativeImeHostNavBar] (M139-M143): static [navigationBarBottomPx]
 *   only — Chromium handles the keyboard natively without resizing the Android `WebView` View.
 * - [WebContainerAndroidInsetMode.HostHandled] (< M139 or surfaces without native inset handoff):
 *   `maxOf(imeBottomPx, navigationBarBottomPx)`.
 * Elsewhere (iOS: WKWebView applies the safe area and the keyboard itself; Desktop) nothing.
 */
internal fun raftArtifactViewerWebBottomInsetPx(
    imeBottomPx: Int,
    navigationBarBottomPx: Int,
    hostPadsWebView: Boolean,
    androidInsetMode: WebContainerAndroidInsetMode = WebContainerAndroidInsetMode.HostHandled,
): Int {
    if (!hostPadsWebView) return 0
    return when (androidInsetMode) {
        WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars -> 0
        WebContainerAndroidInsetMode.NativeImeHostNavBar -> navigationBarBottomPx.coerceAtLeast(0)
        WebContainerAndroidInsetMode.HostHandled -> maxOf(imeBottomPx, navigationBarBottomPx).coerceAtLeast(0)
    }
}

/**
 * Container-owned safe-area policy for the Artifact viewer WebView rendered below
 * [RaftArtifactViewerFrame]'s top bar / status-bar clearance:
 * - Top is always owned by `RaftArtifactViewerFrame` (`applyTop = false`).
 * - Horizontal display cutouts are protected on both Android and iOS (`applyHorizontal = true`),
 *   automatically subtracting inner seams consumed by wide split panes.
 * - Bottom + IME follow [hostPadsWebView]: on Android (`hostPadsWebView = true`) they collaborate
 *   with Chromium's [WebContainerAndroidInsetMode] tier (`M144+` edge-to-edge, `M139-M143` static
 *   nav bar, `< M139` host IME + nav bar); on iOS (`hostPadsWebView = false`) `WKWebView` keeps
 *   its native edge-to-edge bottom + keyboard handling for the Artifact comment composer.
 */
internal fun raftArtifactViewerSafeAreaPolicy(
    hostPadsWebView: Boolean,
): WebContainerSafeAreaPolicy =
    WebContainerSafeAreaPolicy(
        applyTop = false,
        applyBottom = hostPadsWebView,
        applyHorizontal = true,
        applyIme = hostPadsWebView,
        colorMode = WebContainerSafeAreaColorMode.AutoFromPage,
    )

/**
 * Desktop Mode (artin 11-03, "artifact 预览应该要支持一个桌面模式"): the viewer lays the page out at a
 * desktop width ([RaftFilePreviewDesktopViewportWidth] CSS px, the HTML attachment preview's) and
 * fits it to the screen, zoomable, as a phone browser's "Request desktop site" does. Offered on
 * touch devices narrower than that width; the Compose app (a fine pointer, web `pointer: fine`) and
 * a screen already that wide show the page as a desktop does without it.
 *
 * Only where the WebView widens through the injected viewport meta ([viaViewportMeta]: Android and
 * iOS). iOS's earlier `WKWebView.pageZoom` path left the Artifact page a blank, ~0.3x-wide strip
 * (1.19.2 TestFlight, artin 11-04), which is why 1.19.2 hid it there.
 */
internal fun raftArtifactViewerOffersDesktopMode(
    finePointer: Boolean,
    windowWidthDp: Float,
    viaViewportMeta: Boolean = raftWebViewDesktopModeViaViewportMeta,
): Boolean =
    viaViewportMeta && !finePointer && windowWidthDp > 0f && windowWidthDp < RaftFilePreviewDesktopViewportWidth

/**
 * What the viewer's WebView injects: the session writes ([raftArtifactViewerSessionScript]) and, in
 * Desktop Mode on a host that widens through the page's viewport meta ([viaViewportMeta]: Android,
 * whose `useWideViewPort` honours `width=`, and iOS, whose WKWebView always does), the desktop
 * viewport, guarded like the session (rule 1: a top-level document of the web origin only).
 */
internal fun raftArtifactViewerInjectedScript(
    webOrigin: String,
    sessionScript: String,
    desktopMode: Boolean,
    viaViewportMeta: Boolean = raftWebViewDesktopModeViaViewportMeta,
): String {
    if (!desktopMode || !viaViewportMeta) return sessionScript
    val viewport = raftArtifactViewerGuardedScript(webOrigin, raftFilePreviewDesktopViewportScript())
    return if (sessionScript.isBlank()) viewport else sessionScript + "\n" + viewport
}
