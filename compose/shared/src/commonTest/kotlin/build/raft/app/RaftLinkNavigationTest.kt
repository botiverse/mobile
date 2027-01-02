package build.raft.app

import build.raft.app.data.LinkOpenMode
import build.raft.app.settings.raftUrlIsAppStoreRestrictedPurchaseUrl
import build.raft.app.settings.raftUrlIsOwnBillingPath
import build.raft.app.shell.RaftLinkNavigator
import build.raft.app.shell.RaftLinkOpenDecision
import build.raft.app.shell.RaftLinkOpenIntent
import build.raft.app.shell.RaftLinkOpenTarget
import build.raft.app.shell.RaftLinkRejectReason
import build.raft.app.shell.raftInAppBrowserDisplayUrl
import build.raft.app.shell.resolveRaftLinkOpenDecision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
    fun mailTelephoneAndSmsLinksAlwaysUseTheExternalHandler() {
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "mailto:team@example.test"),
            resolveRaftLinkOpenDecision("mailto:team@example.test", LinkOpenMode.InAppBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "tel:+8613800138000"),
            resolveRaftLinkOpenDecision("tel:+8613800138000", LinkOpenMode.InAppBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "sms:+12025550101"),
            resolveRaftLinkOpenDecision("sms:+12025550101", LinkOpenMode.InAppBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "sms:+12025550101&body=Happy%20birthday"),
            resolveRaftLinkOpenDecision("sms:+12025550101&body=Happy%20birthday", LinkOpenMode.InAppBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "sms:+12025550101?body=Happy%20birthday"),
            resolveRaftLinkOpenDecision("sms:+12025550101?body=Happy%20birthday", LinkOpenMode.InAppBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "SMS:+12025550101"),
            resolveRaftLinkOpenDecision("SMS:+12025550101", LinkOpenMode.InAppBrowser),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.Rejected, rejectReason = RaftLinkRejectReason.Invalid),
            resolveRaftLinkOpenDecision("sms:", LinkOpenMode.InAppBrowser),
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
                "im:alice@example.test",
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
        // Non-http(s) custom schemes (mailto/tel/sms) -> external handler.
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "mailto:team@example.test"),
            navigator.open("mailto:team@example.test"),
        )
        assertEquals(
            RaftLinkOpenDecision(RaftLinkOpenTarget.ExternalBrowser, "sms:+12025550101"),
            navigator.open("sms:+12025550101"),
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
                "external:sms:+12025550101",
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
    fun openInstalledAppSetupUrlOpensInRaftEvenBeforeInstalledCacheRefreshesAndRespectsGuards() {
        val entryOpens = mutableListOf<Pair<String, RaftAppEntryRequest>>()
        val externalOpens = mutableListOf<String>()
        val raftWebInAppOpens = mutableListOf<String>()
        val restrictedOpens = mutableListOf<String>()
        val rejections = mutableListOf<RaftLinkRejectReason>()
        val registry = RaftAppEntryRegistry()

        val mobileNavigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { true },
                openExternalBrowser = { externalOpens += it },
                onRejected = { rejections += it },
                isRaftWebPage = { it.startsWith("https://app.raft.build/") },
                openRaftWebPageInApp = { url ->
                    raftWebInAppOpens += url
                    true
                },
                isAppStoreRestrictedPurchaseUrl = { it.contains("stripe.com") },
                openAppStoreRestrictedPurchaseUrl = { url ->
                    restrictedOpens += url
                    true
                },
                openInAppBrowserWithEntryRequest = { url, _, request ->
                    entryOpens += url to request
                    true
                },
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
                appEntryRegistry = registry,
                lookupInstalledAppSync = { origin ->
                    if (origin == "https://stamp.build") {
                        RaftInstalledAppSyncLookup.Matched(
                            RaftInstalledAppOriginMatch(
                                origin = "https://stamp.build",
                                appName = "Stamp",
                                logoUrl = "https://stamp.build/logo.png",
                            ),
                            "srv-cached",
                        )
                    } else {
                        RaftInstalledAppSyncLookup.KnownNotInstalled
                    }
                },
            )

        // 1. Newly installed App not yet in installed-Apps cache still opens via openAppEntry in Raft.
        val freshDecision =
            mobileNavigator.openInstalledAppSetupUrl(
                rawUrl = "https://linear.app/raft/setup",
                appName = "Linear",
                preferredServerId = "srv-1",
            )
        assertEquals(RaftLinkOpenTarget.InAppBrowser, freshDecision.target)
        assertEquals(1, entryOpens.size)
        assertEquals("https://linear.app/raft/setup", entryOpens.single().first)
        assertEquals("https://linear.app", entryOpens.single().second.scopeOrigin)
        assertEquals("Linear", entryOpens.single().second.appName)
        assertEquals("srv-1", entryOpens.single().second.preferredServerId)
        assertTrue(externalOpens.isEmpty())

        // 2. Warm cache enriches logo/appName when absent on the card.
        val cachedDecision =
            mobileNavigator.openInstalledAppSetupUrl(
                rawUrl = "https://stamp.build/setup",
                appName = null,
                preferredServerId = null,
            )
        assertEquals(RaftLinkOpenTarget.InAppBrowser, cachedDecision.target)
        assertEquals(2, entryOpens.size)
        assertEquals("Stamp", entryOpens[1].second.appName)
        assertEquals("srv-cached", entryOpens[1].second.preferredServerId)
        assertEquals("https://stamp.build/logo.png", entryOpens[1].second.appLogoUrl)

        // 3. Own Raft host falls through to ordinary open() instead of minting an App entry.
        val raftDecision = mobileNavigator.openInstalledAppSetupUrl("https://app.raft.build/settings/apps")
        assertEquals(RaftLinkOpenTarget.InAppDestination, raftDecision.target)
        assertEquals(listOf("https://app.raft.build/settings/apps"), raftWebInAppOpens)

        // 4. App Store 3.1.1 restricted URL is intercepted before in-app browser:
        //    - Own billing path opens in-app destination;
        //    - External Stripe checkout returns false in production and rejects cleanly with RouteUnavailable.
        val restrictedDecision = mobileNavigator.openInstalledAppSetupUrl("https://checkout.stripe.com/setup")
        assertEquals(RaftLinkOpenTarget.InAppDestination, restrictedDecision.target)
        assertEquals(listOf("https://checkout.stripe.com/setup"), restrictedOpens)

        val blockedStripeOpens = mutableListOf<String>()
        val blockedStripeRejections = mutableListOf<RaftLinkRejectReason>()
        val stripeBlockingNavigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = { false },
                openExternalBrowser = { externalOpens += it },
                onRejected = { blockedStripeRejections += it },
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build") },
                isAppStoreRestrictedPurchaseUrl = { it.contains("stripe.com") },
                openAppStoreRestrictedPurchaseUrl = {
                    blockedStripeOpens += it
                    false
                },
                debugBuild = false,
            )
        val blockedStripeDecision = stripeBlockingNavigator.openInstalledAppSetupUrl("https://checkout.stripe.com/c/pay_1")
        assertEquals(RaftLinkOpenTarget.Rejected, blockedStripeDecision.target)
        assertEquals(RaftLinkRejectReason.RouteUnavailable, blockedStripeDecision.rejectReason)
        assertEquals(listOf("https://checkout.stripe.com/c/pay_1"), blockedStripeOpens)
        assertEquals(listOf(RaftLinkRejectReason.RouteUnavailable), blockedStripeRejections)

        // 5. Failed in-app browser open releases the registered RaftAppEntryRegistry token.
        var failedToken: String? = null
        val failedRegistry = RaftAppEntryRegistry(newToken = { "tok-fail" })
        val failingEntryNavigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = { false },
                openInAppBrowserWithEntryRequest = { _, token, _ ->
                    failedToken = token
                    false
                },
                openExternalBrowser = {},
                onRejected = {},
                supportsInAppBrowser = { true },
                raftHostsProvider = { setOf("app.raft.build") },
                appEntryRegistry = failedRegistry,
                debugBuild = false,
            )
        val failedDecision =
            failingEntryNavigator.openInstalledAppSetupUrl(
                rawUrl = "https://linear.app/raft/setup",
                appName = "Linear",
                preferredServerId = "srv-1",
            )
        assertEquals(RaftLinkOpenTarget.Rejected, failedDecision.target)
        assertEquals(RaftLinkRejectReason.RouteUnavailable, failedDecision.rejectReason)
        val capturedToken = assertNotNull(failedToken)
        assertNull(failedRegistry.claim(capturedToken, "https://linear.app/raft/setup", "pager-1"))

        // 6. Unsafe scheme is rejected cleanly.
        val rejectedDecision = mobileNavigator.openInstalledAppSetupUrl("javascript:alert(1)")
        assertEquals(RaftLinkOpenTarget.Rejected, rejectedDecision.target)
        assertEquals(listOf(RaftLinkRejectReason.UnsupportedScheme), rejections)

        // 7. Desktop (no in-app browser) falls back to system browser via open().
        val desktopExternal = mutableListOf<String>()
        val desktopNavigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.SystemBrowser },
                openInAppBrowser = { false },
                openExternalBrowser = { desktopExternal += it },
                onRejected = {},
                supportsInAppBrowser = { false },
                raftHostsProvider = { setOf("app.raft.build") },
                debugBuild = false,
            )
        val desktopDecision =
            desktopNavigator.openInstalledAppSetupUrl(
                rawUrl = "https://linear.app/raft/setup",
                appName = "Linear",
                preferredServerId = "srv-1",
            )
        assertEquals(RaftLinkOpenTarget.ExternalBrowser, desktopDecision.target)
        assertEquals(listOf("https://linear.app/raft/setup"), desktopExternal)
    }
}
