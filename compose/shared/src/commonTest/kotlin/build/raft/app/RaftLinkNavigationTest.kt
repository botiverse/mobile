package build.raft.app

import build.raft.app.data.AppLinkApp
import build.raft.app.data.AppLinkResult
import build.raft.app.data.LinkOpenMode
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.settings.SettingsWebViewHostOpenExternalDecision
import build.raft.app.settings.SettingsWebViewHostOpenKind
import build.raft.app.settings.dispatchSettingsWebViewHostOpen
import build.raft.app.settings.raftUrlIsAppStoreRestrictedPurchaseUrl
import build.raft.app.settings.raftUrlIsOwnBillingPath
import build.raft.app.shell.MobileRecentlyUsedEntry
import build.raft.app.shell.MobileRecentlyUsedStore
import build.raft.app.shell.RaftLinkNavigator
import build.raft.app.shell.RaftLinkOpenDecision
import build.raft.app.shell.RaftLinkOpenIntent
import build.raft.app.shell.RaftLinkOpenTarget
import build.raft.app.shell.RaftLinkRejectReason
import build.raft.app.shell.raftInAppBrowserDisplayUrl
import build.raft.app.shell.recordOpenedInstalledAppRecentlyUsed
import build.raft.app.shell.resolveRaftLinkOpenDecision
import build.raft.app.thread.openThreadAppLinkAddress
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RaftLinkNavigationTest {
    @Test
    fun ordinaryHttpLinksFollowTheStoredMode() {
        val url = "https://example.test/docs?q=1#install"

        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, url),
            resolveRaftLinkOpenDecision(url, LinkOpenMode.SystemBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.InAppBrowser, url),
            resolveRaftLinkOpenDecision(url, LinkOpenMode.InAppBrowser),
        )
    }

    @Test
    fun forceExternalOverridesInAppModeForHttpLinks() {
        val url = "https://accounts.example.test/oauth"

        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, url),
            resolveRaftLinkOpenDecision(
                rawUrl = url,
                mode = LinkOpenMode.InAppBrowser,
                intent = RaftLinkOpenIntent.ForceExternal,
            ),
        )
    }

    @Test
    fun appStoreRestrictedPurchaseUrlsNeverOpenWebViewOrInAppSafari() {
        val billingUrl = "https://app.raft.build/s/hq/settings/billing"
        val upgradeUrl = "https://app.raft.build/servers/srv-1/upgrade"
        val stripeUrl = "https://checkout.stripe.com/c/pay/cs_live_123"
        val opened = mutableListOf<String>()
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "view:$it" },
                onRejected = { opened += "rejected:$it" },
                openRaftWebPageInBrowser = { opened += "browser:$it" },
                isRaftWebPage = { it == billingUrl || it == upgradeUrl },
                openRaftWebPageInApp = { opened += "auth_web:$it"; true },
                isAppStoreRestrictedPurchaseUrl = { url ->
                    raftUrlIsAppStoreRestrictedPurchaseUrl(url, "https://app.raft.build", emptySet())
                },
                openAppStoreRestrictedPurchaseUrl = { url ->
                    if (raftUrlIsOwnBillingPath(url, "https://app.raft.build", emptySet())) {
                        opened += "native_billing_view_only:$url"
                        true
                    } else {
                        false
                    }
                },
            )

        // Own billing path redirects to native view-only Plan & Billing (never SFSafariViewController or WebView).
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.InAppDestination, billingUrl),
            navigator.open(billingUrl, RaftLinkOpenIntent.Ordinary),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.InAppDestination, billingUrl),
            navigator.open(billingUrl, RaftLinkOpenIntent.RaftWebPage),
        )
        // /servers/*/upgrade and Stripe URLs are blocked across every intent (never open browser/in-app).
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.Rejected, rejectReason = RaftLinkRejectReason.RouteUnavailable),
            navigator.open(upgradeUrl, RaftLinkOpenIntent.Ordinary),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.Rejected, rejectReason = RaftLinkRejectReason.RouteUnavailable),
            navigator.open(upgradeUrl, RaftLinkOpenIntent.RaftWebPageInBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.Rejected, rejectReason = RaftLinkRejectReason.RouteUnavailable),
            navigator.open(stripeUrl, RaftLinkOpenIntent.Ordinary),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.Rejected, rejectReason = RaftLinkRejectReason.RouteUnavailable),
            navigator.open(stripeUrl, RaftLinkOpenIntent.ForceExternal),
        )
        assertEquals(
            listOf(
                "native_billing_view_only:$billingUrl",
                "native_billing_view_only:$billingUrl",
                "rejected:RouteUnavailable",
                "rejected:RouteUnavailable",
                "rejected:RouteUnavailable",
                "rejected:RouteUnavailable",
            ),
            opened,
        )
    }

    @Test
    fun mailAndTelephoneLinksAlwaysUseTheExternalHandler() {
        assertEquals(
            RaftLinkOpenTarget.ExternalBrowser,
            resolveRaftLinkOpenDecision("mailto:team@example.test", LinkOpenMode.InAppBrowser).target,
        )
        assertEquals(
            RaftLinkOpenTarget.ExternalBrowser,
            resolveRaftLinkOpenDecision("tel:+8613800138000", LinkOpenMode.InAppBrowser).target,
        )
    }

    @Test
    fun unsafeRelativeAndUnknownLinksAreRejected() {
        val rejected =
            listOf(
                "",
                "/relative/path",
                "javascript:alert(1)",
                "data:text/html,hello",
                "file:///tmp/private",
                "content://private/item",
                "intent://open",
                "about:blank",
                "custom://target",
            )

        rejected.forEach { url ->
            assertEquals(
                RaftLinkOpenTarget.Rejected,
                resolveRaftLinkOpenDecision(url, LinkOpenMode.InAppBrowser).target,
                url,
            )
        }
    }

    @Test
    fun browserSubtitleRedactsQueryAndFragment() {
        assertEquals(
            "https://example.test/docs",
            raftInAppBrowserDisplayUrl("https://example.test/docs?token=secret#section"),
        )
    }

    @Test
    fun openAppEntryIgnoresSystemBrowserModeAndRegistersSingleUseToken() {
        val opened = mutableListOf<String>()
        val registry = RaftAppEntryRegistry(newToken = { "tok-1" })
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "external:$it" },
                onRejected = { opened += "rejected:$it" },
                openInAppBrowserWithEntry = { url, token ->
                    opened += "entry:$url|$token"
                    true
                },
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build", "api.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
            )

        val url = "https://stamp.build/pulls/1"
        val request = RaftAppEntryRequest(scopeOrigin = "https://stamp.build", appName = "Stamp", preferredServerId = "srv-1")
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.InAppBrowser, url),
            navigator.openAppEntry(url, request),
        )
        assertEquals(listOf("entry:$url|tok-1"), opened)
        assertEquals(request, registry.claim("tok-1", url, owner = "pager-1"))
    }

    @Test
    fun openAppEntryFallsBackToOrdinaryOpenOnInvalidScopeOrDesktop() {
        val opened = mutableListOf<String>()
        val registry = RaftAppEntryRegistry(newToken = { "tok-unused" })
        fun makeNavigator(supportsInApp: Boolean, debug: Boolean) =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "external:$it" },
                onRejected = { opened += "rejected:$it" },
                openInAppBrowserWithEntry = { url, token ->
                    opened += "entry:$url|$token"
                    true
                },
                supportsInAppBrowser = { supportsInApp },
                raftHostsProvider = { setOf("app.raft.build", "api.raft.build") },
                debugBuild = debug,
                appEntryRegistry = registry,
            )

        // Off-origin scope falls back to ordinary open (SystemBrowser).
        makeNavigator(supportsInApp = true, debug = false).openAppEntry(
            "https://other.example/home",
            RaftAppEntryRequest(scopeOrigin = "https://stamp.build"),
        )
        // Raft own host scope falls back to ordinary open.
        makeNavigator(supportsInApp = true, debug = false).openAppEntry(
            "https://app.raft.build/s/hq",
            RaftAppEntryRequest(scopeOrigin = "https://app.raft.build"),
        )
        // Non-debug http loopback falls back to ordinary open.
        makeNavigator(supportsInApp = true, debug = false).openAppEntry(
            "http://10.0.2.2:3000/app",
            RaftAppEntryRequest(scopeOrigin = "http://10.0.2.2:3000"),
        )
        // Debug emulator loopback 10.0.2.2 opens as an App entry (#356 Decision #8).
        makeNavigator(supportsInApp = true, debug = true).openAppEntry(
            "http://10.0.2.2:3000/app",
            RaftAppEntryRequest(scopeOrigin = "http://10.0.2.2:3000", appName = "DevApp"),
        )
        // Desktop (supportsInAppBrowser = false) falls back to ordinary open.
        makeNavigator(supportsInApp = false, debug = false).openAppEntry(
            "https://stamp.build/pulls/2",
            RaftAppEntryRequest(scopeOrigin = "https://stamp.build"),
        )

        assertEquals(
            listOf(
                "external:https://other.example/home",
                "external:https://app.raft.build/s/hq",
                "external:http://10.0.2.2:3000/app",
                "entry:http://10.0.2.2:3000/app|tok-unused",
                "external:https://stamp.build/pulls/2",
            ),
            opened,
        )
    }

    @Test
    fun inAppBrowserRoutesRaftHostsOutOnAndroidAsWellAsIos() {
        val webBase = "https://app.raft.build"
        val apiBase = "https://api.raft.build"

        assertEquals(
            true,
            raftInAppBrowserShouldRouteNavigation(
                candidateUrl = "https://app.raft.build/s/hq",
                activeWebBaseUrl = webBase,
                appStoreBillingRules = false,
                useEphemeralStore = false,
                activeApiBaseUrl = apiBase,
                appHosts = emptySet(),
            ),
        )
        assertEquals(
            true,
            raftInAppBrowserShouldRouteNavigation(
                candidateUrl = "https://api.raft.build/api/oauth/authorize?client_id=x",
                activeWebBaseUrl = webBase,
                appStoreBillingRules = false,
                useEphemeralStore = false,
                activeApiBaseUrl = apiBase,
                appHosts = emptySet(),
            ),
        )
        assertEquals(
            false,
            raftInAppBrowserShouldRouteNavigation(
                candidateUrl = "https://stamp.build/pulls/1",
                activeWebBaseUrl = webBase,
                appStoreBillingRules = false,
                useEphemeralStore = false,
                activeApiBaseUrl = apiBase,
                appHosts = emptySet(),
            ),
        )
    }

    @Test
    fun externalLinkRoutingSplitOpensOnlyInstalledAppsInRaftAndOthersInSystemInAppBrowser() {
        val opened = mutableListOf<String>()
        val registry = RaftAppEntryRegistry(newToken = { "tok-split" })
        val navigator =
            RaftLinkNavigator(
                // Even if legacy stored preference was InAppBrowser, ordinary third-party http(s)
                // links ALWAYS route directly to the system in-app browser (Chrome Custom Tabs /
                // SFSafariViewController) with no settings toggle and no confirmation prompt.
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "external:$it" },
                openSystemInAppBrowser = { opened += "system_in_app:$it" },
                onRejected = { opened += "rejected:$it" },
                openInAppBrowserWithEntry = { url, token ->
                    opened += "entry:$url|$token"
                    true
                },
                supportsInAppBrowser = { true },
                supportsIsolatedWebViewProfile = { true },
                raftHostsProvider = { setOf("app.raft.build", "api.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
            )

        // Ordinary third-party http(s) link -> system in-app browser (never Raft WebView).
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "https://docs.example.com/push"),
            navigator.open("https://docs.example.com/push"),
        )
        // Explicit ForceExternal ("Open in browser" / connect_account) -> external browser app.
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "https://accounts.example.com/oauth"),
            navigator.open("https://accounts.example.com/oauth", RaftLinkOpenIntent.ForceExternal),
        )
        // Non-http(s) custom schemes (mailto/tel) -> external handler.
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "mailto:team@example.test"),
            navigator.open("mailto:team@example.test"),
        )
        // Installed Raft App entry -> Raft in-app browser stack page (even without MULTI_PROFILE).
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.InAppBrowser, "https://stamp.build/pulls/9"),
            navigator.openAppEntry(
                "https://stamp.build/pulls/9",
                RaftAppEntryRequest(scopeOrigin = "https://stamp.build", appName = "Stamp"),
            ),
        )
        assertEquals(
            listOf(
                "system_in_app:https://docs.example.com/push",
                "external:https://accounts.example.com/oauth",
                "external:mailto:team@example.test",
                "entry:https://stamp.build/pulls/9|tok-split",
            ),
            opened,
        )
    }

    @Test
    fun ordinaryLinkMatchingInstalledAppPromotesToAppEntryEvenWithoutMultiProfileAndInSystemBrowserMode() {
        val opened = mutableListOf<String>()
        val registry = RaftAppEntryRegistry(newToken = { "tok-stamp" })
        val stampMatch =
            RaftInstalledAppOriginMatch(
                origin = "https://stamp.build",
                appName = "Stamp",
                logoUrl = "https://api.raft.build/logos/stamp.webp",
            )
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "external:$it" },
                onRejected = { opened += "rejected:$it" },
                openInAppBrowserWithEntryRequest = { url, token, req ->
                    opened += "entry:$url|$token|${req.scopeOrigin}|${req.appName}|${req.preferredServerId}|${req.appLogoUrl}"
                    true
                },
                supportsInAppBrowser = { true },
                supportsIsolatedWebViewProfile = { false },
                raftHostsProvider = { setOf("app.raft.build", "api.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
                lookupInstalledAppSync = { origin ->
                    if (origin == "https://stamp.build") {
                        RaftInstalledAppSyncLookup.Matched(stampMatch, "srv-1")
                    } else {
                        RaftInstalledAppSyncLookup.KnownNotInstalled
                    }
                },
            )

        // Installed Raft App link promotes to Layer 2 openAppEntry even in SystemBrowser mode and without MULTI_PROFILE.
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.InAppBrowser, "https://stamp.build/s/raft/github/botiverse/mobile/pull/1"),
            navigator.open("https://stamp.build/s/raft/github/botiverse/mobile/pull/1"),
        )
        // Non-App third-party link still fails closed to ExternalBrowser.
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "https://github.com/botiverse/mobile/pull/1"),
            navigator.open("https://github.com/botiverse/mobile/pull/1"),
        )
        // Explicit ForceExternal ("Open in browser") never promotes to openAppEntry.
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "https://stamp.build/s/raft/github/botiverse/mobile/pull/1"),
            navigator.open("https://stamp.build/s/raft/github/botiverse/mobile/pull/1", RaftLinkOpenIntent.ForceExternal),
        )
        assertEquals(
            listOf(
                "entry:https://stamp.build/s/raft/github/botiverse/mobile/pull/1|tok-stamp|https://stamp.build|Stamp|srv-1|https://api.raft.build/logos/stamp.webp",
                "external:https://github.com/botiverse/mobile/pull/1",
                "external:https://stamp.build/s/raft/github/botiverse/mobile/pull/1",
            ),
            opened,
        )
    }

    @Test
    fun installedAppLookupRespectsPrecedenceOfAppStoreArtifactJoinOwnLinkAndRaftHosts() {
        val opened = mutableListOf<String>()
        var lookupCalls = 0
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "external:$it" },
                onRejected = { opened += "rejected:$it" },
                openArtifactAddress = { url ->
                    if (url.contains("/artifacts/")) {
                        opened += "artifact:$url"
                        true
                    } else {
                        false
                    }
                },
                openServerJoinLink = { url ->
                    if (url.contains("/join/")) {
                        opened += "join:$url"
                        true
                    } else {
                        false
                    }
                },
                openOwnLink = { url ->
                    if (url.contains("/c/")) {
                        opened += "own:$url"
                        true
                    } else {
                        false
                    }
                },
                isAppStoreRestrictedPurchaseUrl = { it.startsWith("https://checkout.stripe.com/") },
                supportsInAppBrowser = { true },
                supportsIsolatedWebViewProfile = { true },
                raftHostsProvider = { setOf("app.raft.build", "api.raft.build") },
                debugBuild = false,
                lookupInstalledAppSync = {
                    lookupCalls += 1
                    RaftInstalledAppSyncLookup.Matched(RaftInstalledAppOriginMatch(it, "Spoof"), "srv-1")
                },
            )

        navigator.open("https://checkout.stripe.com/pay/1")
        navigator.open("https://app.raft.build/artifacts/art-1")
        navigator.open("https://app.raft.build/join/tok-1")
        navigator.open("https://app.raft.build/s/hq/c/chan-1")
        navigator.open("https://app.raft.build/about")
        navigator.open("mailto:hi@raft.build")

        assertEquals(0, lookupCalls)
        assertEquals(
            listOf(
                "rejected:RouteUnavailable",
                "artifact:https://app.raft.build/artifacts/art-1",
                "join:https://app.raft.build/join/tok-1",
                "own:https://app.raft.build/s/hq/c/chan-1",
                "external:https://app.raft.build/about",
                "external:mailto:hi@raft.build",
            ),
            opened,
        )
    }

    @Test
    fun coldCacheAsyncLookupPromotesMatchedInstalledAppAndFallsBackOnMiss() {
        val opened = mutableListOf<String>()
        val registry = RaftAppEntryRegistry(newToken = { "tok-async" })
        var pendingOnMatched: ((RaftInstalledAppOriginMatch, String) -> Unit)? = null
        var pendingOnFallback: (() -> Unit)? = null
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = { opened += "in_app:$it"; true },
                openExternalBrowser = { opened += "external:$it" },
                onRejected = { opened += "rejected:$it" },
                openInAppBrowserWithEntryRequest = { url, token, req ->
                    opened += "entry:$url|$token|${req.scopeOrigin}|${req.appName}"
                    true
                },
                supportsInAppBrowser = { true },
                supportsIsolatedWebViewProfile = { false },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
                lookupInstalledAppSync = { RaftInstalledAppSyncLookup.NotLoaded },
                lookupInstalledAppAsync = { _, _, onMatched, onFallback ->
                    pendingOnMatched = onMatched
                    pendingOnFallback = onFallback
                    true
                },
            )

        // Matched async lookup opens via openAppEntry.
        navigator.open("https://stamp.build/pulls/42")
        pendingOnMatched?.invoke(RaftInstalledAppOriginMatch("https://stamp.build", "Stamp"), "srv-1")

        // Unmatched async lookup falls back to ordinary Layer 3 / ExternalBrowser (fail closed without MULTI_PROFILE).
        navigator.open("https://example.org/docs")
        pendingOnFallback?.invoke()

        assertEquals(
            listOf(
                "entry:https://stamp.build/pulls/42|tok-async|https://stamp.build|Stamp",
                "external:https://example.org/docs",
            ),
            opened,
        )
    }

    @Test
    fun opensAsInstalledAppInRaftAndAppCardLinkLeavesRaftMatchWebRules() {
        val mobileNavigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { true },
                openExternalBrowser = {},
                onRejected = {},
                supportsInAppBrowser = { true },
                isAppStoreRestrictedPurchaseUrl = { it.contains("stripe.com") },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
                lookupInstalledAppSync = { origin ->
                    if (origin == "https://stamp.build") {
                        RaftInstalledAppSyncLookup.Matched(
                            RaftInstalledAppOriginMatch("https://stamp.build", "Stamp"),
                            "srv-1",
                        )
                    } else {
                        RaftInstalledAppSyncLookup.KnownNotInstalled
                    }
                },
            )
        assertTrue(mobileNavigator.opensAsInstalledAppInRaft("https://stamp.build/pulls/7"))
        assertFalse(mobileNavigator.opensAsInstalledAppInRaft("https://github.com/botiverse/mobile"))
        assertFalse(mobileNavigator.opensAsInstalledAppInRaft("https://app.raft.build/settings"))
        assertFalse(mobileNavigator.opensAsInstalledAppInRaft("https://checkout.stripe.com/pay"))

        // App link card buttons: own origin or installed App opens in Raft (no ↗); other external links leave Raft.
        assertTrue(
            mobileNavigator.canOpenAppLinkCardInRaft(
                cardUrl = "https://github.com/botiverse/mobile/pull/1",
                targetUrl = "https://github.com/botiverse/mobile/pull/1/files",
            ),
        )
        assertTrue(
            mobileNavigator.canOpenAppLinkCardInRaft(
                cardUrl = "https://github.com/botiverse/mobile/pull/1",
                targetUrl = "https://stamp.build/github/botiverse/mobile/pull/1",
            ),
        )
        assertFalse(
            mobileNavigator.canOpenAppLinkCardInRaft(
                cardUrl = "https://github.com/botiverse/mobile/pull/1",
                targetUrl = "https://docs.example.org/guide",
            ),
        )

        // Desktop / hosts without in-app browser always report links as leaving Raft (keep ↗).
        val desktopNavigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { false },
                openExternalBrowser = {},
                onRejected = {},
                supportsInAppBrowser = { false },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
                lookupInstalledAppSync = { origin ->
                    RaftInstalledAppSyncLookup.Matched(RaftInstalledAppOriginMatch(origin, "Stamp"), "srv-1")
                },
            )
        assertFalse(desktopNavigator.opensAsInstalledAppInRaft("https://stamp.build/pulls/7"))
        assertFalse(
            desktopNavigator.canOpenAppLinkCardInRaft(
                cardUrl = "https://stamp.build/pulls/7",
                targetUrl = "https://stamp.build/pulls/7",
            ),
        )
    }

    @Test
    fun externalLinkOpensRecordIntoRecentlyUsedWithoutDuplicatingArtifactsAppsOrOwnRaftRoutes() {
        val recentStore = MobileRecentlyUsedStore()
        val registry = RaftAppEntryRegistry(newToken = { "tok-recent" })
        val stampMatch =
            RaftInstalledAppOriginMatch(
                origin = "https://stamp.build",
                appName = "Stamp",
                logoUrl = "https://api.raft.build/logos/stamp.webp",
            )
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { true },
                openExternalBrowser = {},
                openSystemInAppBrowser = {},
                onRejected = {},
                openArtifactAddress = { it.contains("/artifacts/") },
                openServerJoinLink = { it.contains("/join/") },
                openOwnLink = { it.contains("/c/") },
                isRaftWebPage = { it.startsWith("https://app.raft.build/s/") || it == "https://app.raft.build/about" },
                openRaftWebPageInApp = { true },
                isAppStoreRestrictedPurchaseUrl = { it.startsWith("https://checkout.stripe.com/") },
                openInAppBrowserWithEntryRequest = { _, _, _ -> true },
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build", "api.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
                lookupInstalledAppSync = { origin ->
                    if (origin == "https://stamp.build") {
                        RaftInstalledAppSyncLookup.Matched(stampMatch, "srv-1")
                    } else {
                        RaftInstalledAppSyncLookup.KnownNotInstalled
                    }
                },
                onExternalLinkOpened = { url, title, faviconUrl ->
                    recentStore.recordLink("acc-1", "srv-1", url, title, faviconUrl)
                },
            )

        // Should NOT be recorded as external links:
        navigator.open("https://app.raft.build/artifacts/art-1")
        navigator.open("https://app.raft.build/join/tok-1")
        navigator.open("https://app.raft.build/s/hq/c/chan-1")
        navigator.open("https://app.raft.build/about")
        navigator.open("https://app.raft.build/s/hq/settings/security", RaftLinkOpenIntent.RaftWebPageInBrowser)
        navigator.open("https://api.raft.build/api/oauth/authorize?client_id=x")
        navigator.open("https://checkout.stripe.com/pay/1")
        navigator.open("https://stamp.build/pulls/1")
        navigator.openAppEntry(
            "https://stamp.build/pulls/2",
            RaftAppEntryRequest(scopeOrigin = "https://stamp.build", appName = "Stamp"),
        )
        navigator.open("mailto:hi@raft.build")
        navigator.open("tel:+1234567890")
        navigator.open("javascript:alert(1)")
        assertEquals(emptyList(), recentStore.recentItems("acc-1", "srv-1"))

        // Should be recorded as external links (with defaulted or explicit title/favicon):
        navigator.open("https://docs.raft.build/getting-started")
        navigator.open(
            rawUrl = "https://example.org/handbook",
            title = "Team Handbook",
            faviconUrl = "https://example.org/assets/icon.png",
        )
        navigator.open("https://github.com/botiverse/mobile", RaftLinkOpenIntent.ForceExternal)

        val recorded = recentStore.recentItems("acc-1", "srv-1")
        assertEquals(
            listOf(
                MobileRecentlyUsedEntry.Link(
                    url = "https://github.com/botiverse/mobile",
                    title = "github.com/botiverse/mobile",
                    faviconUrl = null,
                ),
                MobileRecentlyUsedEntry.Link(
                    url = "https://example.org/handbook",
                    title = "Team Handbook",
                    faviconUrl = "https://example.org/assets/icon.png",
                ),
                MobileRecentlyUsedEntry.Link(
                    url = "https://docs.raft.build/getting-started",
                    title = "docs.raft.build/getting-started",
                    faviconUrl = null,
                ),
            ),
            recorded,
        )
    }

    @Test
    fun coldCacheAsyncLookupRecordsExternalLinkOnlyOnFallbackAndNeverOnInstalledAppMatch() {
        val recentStore = MobileRecentlyUsedStore()
        val registry = RaftAppEntryRegistry(newToken = { "tok-async-recent" })
        var pendingOnMatched: ((RaftInstalledAppOriginMatch, String) -> Unit)? = null
        var pendingOnFallback: (() -> Unit)? = null
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { true },
                openExternalBrowser = {},
                openSystemInAppBrowser = {},
                onRejected = {},
                openInAppBrowserWithEntryRequest = { _, _, _ -> true },
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
                lookupInstalledAppSync = { RaftInstalledAppSyncLookup.NotLoaded },
                lookupInstalledAppAsync = { _, _, onMatched, onFallback ->
                    pendingOnMatched = onMatched
                    pendingOnFallback = onFallback
                    true
                },
                onExternalLinkOpened = { url, title, faviconUrl ->
                    recentStore.recordLink("acc-1", "srv-1", url, title, faviconUrl)
                },
            )

        // Matched installed App via async lookup -> never recorded as external Link.
        navigator.open("https://stamp.build/pulls/42")
        pendingOnMatched?.invoke(RaftInstalledAppOriginMatch("https://stamp.build", "Stamp"), "srv-1")
        assertEquals(emptyList(), recentStore.recentItems("acc-1", "srv-1"))

        // Unmatched async lookup falls back to ordinary external open -> recorded with metadata preserved.
        navigator.open(
            rawUrl = "https://example.org/docs",
            title = "Example Docs",
            faviconUrl = "https://example.org/icon.png",
        )
        pendingOnFallback?.invoke()
        assertEquals(
            listOf(
                MobileRecentlyUsedEntry.Link(
                    url = "https://example.org/docs",
                    title = "Example Docs",
                    faviconUrl = "https://example.org/icon.png",
                ),
            ),
            recentStore.recentItems("acc-1", "srv-1"),
        )
    }

    @Test
    fun openAppEntryRecordsInstalledAppsFromChatLinksAppCardsAndSettingsAndDeduplicatesWithMoreRail() = runTest {
        val stampId = "11111111-2222-4333-8444-555555555555"
        val linearId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val vaultId = "99999999-8888-4777-8666-555555555555"
        val stampPlace =
            RaftRailPlaceApp(
                clientId = stampId,
                name = "Stamp",
                iconUrl = "/api/integration-logos/stamp.webp",
                homepageUrl = "https://stamp.build",
            )
        val linearPlace =
            RaftRailPlaceApp(
                clientId = linearId,
                name = "Linear",
                iconUrl = "/api/integration-logos/linear.webp",
                homepageUrl = "https://linear.app/team",
            )
        val placesByOrigin =
            mutableMapOf(
                "https://stamp.build" to stampPlace,
                "https://linear.app" to linearPlace,
            )
        val recentStore = MobileRecentlyUsedStore()
        val registry = RaftAppEntryRegistry(newToken = { "tok-app-recent" })
        var openAppEntrySucceeds = true
        var pendingOnMatched: ((RaftInstalledAppOriginMatch, String) -> Unit)? = null
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { true },
                openExternalBrowser = {},
                openSystemInAppBrowser = {},
                onRejected = {},
                openInAppBrowserWithEntryRequest = { _, _, _ -> openAppEntrySucceeds },
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
                lookupInstalledAppSync = { origin ->
                    when (origin) {
                        "https://stamp.build" ->
                            RaftInstalledAppSyncLookup.Matched(
                                match =
                                    RaftInstalledAppOriginMatch(
                                        origin = "https://stamp.build",
                                        appName = "Stamp",
                                        logoUrl = "https://api.raft.build/api/integration-logos/stamp.webp",
                                        clientId = stampId,
                                        homepageUrl = "https://stamp.build",
                                    ),
                                serverId = "srv-1",
                            )
                        "https://linear.app" -> RaftInstalledAppSyncLookup.NotLoaded
                        "https://vault.example" ->
                            RaftInstalledAppSyncLookup.Matched(
                                // Simulates modern GET integrations/app-origins before placeableApps loaded.
                                match =
                                    RaftInstalledAppOriginMatch(
                                        origin = "https://vault.example",
                                        appName = null,
                                        logoUrl = "https://api.raft.build/api/integration-logos/vault.webp",
                                    ),
                                serverId = "srv-1",
                            )
                        else -> RaftInstalledAppSyncLookup.KnownNotInstalled
                    }
                },
                lookupInstalledAppAsync = { _, _, onMatched, _ ->
                    pendingOnMatched = onMatched
                    true
                },
                onAppEntryOpened = { url, request ->
                    recordOpenedInstalledAppRecentlyUsed(
                        store = recentStore,
                        accountId = "acc-1",
                        serverId = "srv-1",
                        url = url,
                        request = request,
                        placeApp = placesByOrigin[request.scopeOrigin],
                    )
                },
            )

        // 1. Chat link (sync hit) -> records Stamp with canonical UUID clientId.
        navigator.open("https://stamp.build/github/botiverse/mobile/pull/42")
        assertEquals(
            listOf(
                MobileRecentlyUsedEntry.App(
                    clientId = stampId,
                    name = "Stamp",
                    iconUrl = "/api/integration-logos/stamp.webp",
                    homepageUrl = "https://stamp.build",
                ),
            ),
            recentStore.recentItems("acc-1", "srv-1"),
        )

        // 2. Chat link (cold-cache async hit without clientId on match) -> resolves Linear via placeApp.
        navigator.open("https://linear.app/team/issue/RAF-10")
        pendingOnMatched?.invoke(
            RaftInstalledAppOriginMatch(origin = "https://linear.app", appName = null, logoUrl = null),
            "srv-1",
        )
        assertEquals(
            listOf("app:$linearId", "app:$stampId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )
        val recordedLinear = assertIs<MobileRecentlyUsedEntry.App>(recentStore.recentItems("acc-1", "srv-1").first())
        assertEquals("Linear", recordedLinear.name)
        assertEquals("https://linear.app/team", recordedLinear.homepageUrl)

        // 3. App link card (same-origin Stamp card AND cross-origin "Review in Stamp" button) -> bumps & deduplicates Stamp.
        val stampCard =
            AppLinkResult.Card(
                url = "https://stamp.build/github/botiverse/mobile/pull/42",
                app = AppLinkApp(name = "Stamp", icon = "https://card.icon/stamp.png"),
                title = "PR #42",
            )
        openThreadAppLinkAddress(
            address = "https://stamp.build/github/botiverse/mobile/pull/42/files",
            card = stampCard,
            preferredServerId = "srv-1",
            openLink = { navigator.open(it) },
            openAppEntry = { url, req -> navigator.openAppEntry(url, req) },
            openInSystemBrowser = {},
        )
        assertEquals(
            listOf("app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )

        val githubCard =
            AppLinkResult.Card(
                url = "https://github.com/botiverse/mobile/pull/42",
                app = AppLinkApp(name = "GitHub", icon = "https://card.icon/github.png"),
                title = "PR #42",
            )
        openThreadAppLinkAddress(
            address = "https://stamp.build/github/botiverse/mobile/pull/42",
            card = githubCard,
            preferredServerId = "srv-1",
            openLink = { navigator.open(it) },
            openAppEntry = { url, req -> navigator.openAppEntry(url, req) },
            openInSystemBrowser = {},
            lookupInstalledApp = {
                RaftInstalledAppSyncLookup.Matched(
                    RaftInstalledAppOriginMatch(origin = "https://stamp.build", appName = null, logoUrl = null),
                    serverId = "srv-1",
                )
            },
        )
        assertEquals(
            listOf("app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )
        assertEquals("Stamp", assertIs<MobileRecentlyUsedEntry.App>(recentStore.recentItems("acc-1", "srv-1").first()).name)

        // 4. Settings > Apps (#host=open-app) -> records/bumps Stamp and stays deduplicated.
        val settingsResult =
            dispatchSettingsWebViewHostOpen(
                decision =
                    SettingsWebViewHostOpenExternalDecision(
                        targetUrl = "https://stamp.build/home",
                        previousHash = "",
                        requestPageUrl = "https://app.raft.build/s/hq/apps#host=open-app&to=https%3A%2F%2Fstamp.build%2Fhome",
                        kind = SettingsWebViewHostOpenKind.App,
                    ),
                opensAppEntries = true,
                currentServerId = "srv-1",
                verifyInstalledAppOrigin = { _, _ ->
                    RaftInstalledAppOriginMatch(
                        origin = "https://stamp.build",
                        appName = "Stamp",
                        logoUrl = "https://api.raft.build/api/integration-logos/stamp.webp",
                        clientId = stampId,
                        homepageUrl = "https://stamp.build",
                    )
                },
                openAppEntry = { url, req -> navigator.openAppEntry(url, req) },
                openExternal = {},
            )
        assertEquals("entry", settingsResult)
        assertEquals(
            listOf("app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )

        // 5. Opening Stamp from More/Rail grid deduplicates to ONE canonical entry and respects tab-bar exclusion.
        recentStore.recordApp(
            accountId = "acc-1",
            serverId = "srv-1",
            clientId = stampId,
            name = "Stamp",
            iconUrl = "/api/integration-logos/stamp.webp",
            homepageUrl = "https://stamp.build",
        )
        assertEquals(
            listOf("app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )
        assertEquals(
            listOf("app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1", excludedPlaceKeys = setOf("app:$stampId")).map { it.placeKey },
        )

        // 6. Origin-only match (before placeableApps has Vault) records cleanly and self-heals when canonical clientId arrives.
        navigator.open("https://vault.example/secrets")
        val vaultFallback = assertIs<MobileRecentlyUsedEntry.App>(recentStore.recentItems("acc-1", "srv-1").first())
        assertEquals("https://vault.example", vaultFallback.clientId)
        assertEquals("vault.example", vaultFallback.name)
        assertEquals("https://api.raft.build/api/integration-logos/vault.webp", vaultFallback.iconUrl)

        recentStore.recordApp(
            accountId = "acc-1",
            serverId = "srv-1",
            clientId = vaultId,
            name = "Vault",
            iconUrl = "/api/integration-logos/vault.webp",
            homepageUrl = "https://vault.example/home",
        )
        assertEquals(
            listOf("app:$vaultId", "app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )
        // Re-opening Vault later via origin-only fallback reuses canonical UUID, preserves "Vault", and creates no duplicate.
        navigator.open("https://vault.example/keys")
        assertEquals(
            listOf("app:$vaultId", "app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )
        val healedVault = assertIs<MobileRecentlyUsedEntry.App>(recentStore.recentItems("acc-1", "srv-1").first())
        assertEquals("Vault", healedVault.name)
        assertEquals("https://vault.example/home", healedVault.homepageUrl)

        // 7. Failed openAppEntry never records into recently used.
        openAppEntrySucceeds = false
        navigator.openAppEntry(
            "https://never-opened.example/home",
            RaftAppEntryRequest(
                scopeOrigin = "https://never-opened.example",
                appName = "Never Opened",
                preferredServerId = "srv-1",
                appClientId = "77777777-7777-4777-8777-777777777777",
                appHomepageUrl = "https://never-opened.example",
            ),
        )
        assertEquals(
            listOf("app:$vaultId", "app:$stampId", "app:$linearId"),
            recentStore.recentItems("acc-1", "srv-1").map { it.placeKey },
        )
    }
}
