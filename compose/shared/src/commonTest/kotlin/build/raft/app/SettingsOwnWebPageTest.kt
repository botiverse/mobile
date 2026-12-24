package build.raft.app

import build.raft.app.compat.json.JSONObject
import build.raft.app.settings.RaftOwnWebPageNavigation
import build.raft.app.settings.raftAuthenticatedOwnWebPageUrlOrNull
import build.raft.app.settings.raftOwnWebPageAsksHostClose
import build.raft.app.settings.raftOwnWebPageDeclaresHostOpenIntent
import build.raft.app.settings.raftOwnWebPageHostOpenIntentTarget
import build.raft.app.settings.RAFT_RECAP_2026_SAFE_AREA_BACKDROP_ARGB
import build.raft.app.settings.raftOwnWebPageIsChromeless
import build.raft.app.settings.raftOwnWebPageSafeAreaPolicy
import build.raft.app.settings.resolveSettingsOwnWebViewRenderUrl
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import build.raft.app.settings.SETTINGS_WEB_VIEW_TARGET_URL
import build.raft.app.settings.raftOwnWebPageNavigation
import build.raft.app.settings.stripRaftOwnWebPageEmbedParams
import build.raft.app.shell.RaftOwnLinkRoute
import build.raft.app.shell.raftOwnLinkRoute
import build.raft.app.agents.RaftSetupDialog
import build.raft.app.agents.RaftSetupDialogLink
import build.raft.app.settings.raftUrlIsAppStoreRestrictedPurchaseUrl
import build.raft.app.settings.raftUrlIsOwnBillingPath
import build.raft.app.settings.settingsOwnWebExternalOpenIntent
import build.raft.app.shell.RaftLinkOpenIntent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsOwnWebPageTest {
    private val prodBase = "https://app.raft.build"
    private val stagingBase = "https://raft-app-staging.botiverse.dev"

    @Test
    fun validatorRequiresExactActiveEnvironmentOriginAndAppendsEmbedParams() {
        assertEquals(
            "$prodBase/s/hq/settings/account?embed=raft-settings-v1&shell=host#passkeys",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "$prodBase/s/hq/settings/account#passkeys",
                activeWebBaseUrl = prodBase,
                blockAppStoreBilling = false,
            ),
        )
        assertEquals(
            "$stagingBase/s/hq/settings/billing?upgrade=history_30d&lang=en&embed=raft-settings-v1&shell=host",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "$stagingBase/s/hq/settings/billing?upgrade=history_30d&lang=en",
                activeWebBaseUrl = "$stagingBase/",
                blockAppStoreBilling = false,
            ),
        )
        // Explicit default port and uppercase host match normalized active origin.
        assertEquals(
            "https://app.raft.build:443/s/hq/tasks?embed=raft-settings-v1&shell=host",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "https://app.raft.build:443/s/hq/tasks",
                activeWebBaseUrl = prodBase,
                blockAppStoreBilling = false,
            ),
        )
        assertEquals(
            "HTTPS://APP.RAFT.BUILD/s/hq/tasks?embed=raft-settings-v1&shell=host",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "HTTPS://APP.RAFT.BUILD/s/hq/tasks",
                activeWebBaseUrl = prodBase,
                blockAppStoreBilling = false,
            ),
        )
        // Reserved host/embed params (embed, shell, back, chrome, host*) are stripped on entry so
        // untrusted links cannot smuggle dead back buttons or host toolbar contracts.
        assertEquals(
            "$prodBase/s/hq/apps?tab=all&embed=raft-settings-v1&shell=host",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl =
                    "$prodBase/s/hq/apps?embed=0&tab=all&shell=web&back=host&chrome=none" +
                        "&hostMenu=copy-link&hostOpen=message&hostBar=apps&hostConversation=c1&hostToolbar=1" +
                        "&hostDesktop=on&hostLoaded=1&HOSTCUSTOM=1&%62ack=host",
                activeWebBaseUrl = prodBase,
                blockAppStoreBilling = false,
            ),
        )
        // Reserved embed/host params are stripped even when embedHostShell = false (pageData entry).
        assertEquals(
            "$prodBase/s/hq/apps?tab=all#top",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = " $prodBase/s/hq/apps?tab=all&back=host&chrome=none&hostMenu=copy-link#top ",
                activeWebBaseUrl = prodBase,
                embedHostShell = false,
                blockAppStoreBilling = false,
            ),
        )
        // #host=... fragments are stripped on entry to prevent command smuggling.
        assertEquals(
            "$prodBase/s/hq/apps?embed=raft-settings-v1&shell=host",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "$prodBase/s/hq/apps#host=open-external&to=https%3A%2F%2Fevil.example",
                activeWebBaseUrl = prodBase,
                blockAppStoreBilling = false,
            ),
        )
        assertEquals(
            "$prodBase/s/hq/apps",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "$prodBase/s/hq/apps#host=close",
                activeWebBaseUrl = prodBase,
                embedHostShell = false,
                blockAppStoreBilling = false,
            ),
        )
        assertEquals(
            "$prodBase/s/hq/apps",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "$prodBase/s/hq/apps#HOST=close",
                activeWebBaseUrl = prodBase,
                embedHostShell = false,
                blockAppStoreBilling = false,
            ),
        )
    }

    @Test
    fun validatorFailsClosedAcrossEnvironmentsEncodedBypassesBackslashesAndUnsafeTargets() {
        val rejectedOnStaging =
            listOf(
                "",
                "   ",
                "$prodBase/s/hq/apps",
                "HTTPS://APP.RAFT.BUILD/s/hq/apps",
                "https://open.raft.build/s/hq/apps",
                "https://raft-app-staging.botiverse.dev./s/hq/apps",
                "https://raft-app-staging.botiverse.dev../s/hq/apps",
                "http://raft-app-staging.botiverse.dev/s/hq/apps",
                "https://raft-app-staging.botiverse.dev.evil.test/s/hq/apps",
                "https://user@raft-app-staging.botiverse.dev/s/hq/apps",
                "https://raft-app-staging.botiverse.dev\\@evil.test/s/hq/apps",
                "https://raft-app-staging.botiverse.dev\\evil.test/s/hq/apps",
                "$stagingBase/s/hq\\apps",
                "$stagingBase/s/hq/%5capps",
                "$stagingBase/s/hq/%5C_raft",
                "$stagingBase/%2f_raft/login",
                "$stagingBase/s/hq%2Fsettings/billing",
                "$stagingBase/_raft/login",
                "$stagingBase/_raft",
                "$stagingBase/s/hq/_raft",
                "$stagingBase/s/hq/_raft/bridge",
                "$stagingBase/%5fraft/login",
                "$stagingBase/a/../_raft",
                "$stagingBase/s/hq/%ZZ",
                "$stagingBase/s/hq/apps?ticket=one-time",
                "$stagingBase/s/hq/apps?a=1&TICKET=secret#frag",
                "$stagingBase/s/hq/apps?%74icket=secret",
                "$stagingBase/s/hq/apps?%ZZ=1",
                "https://a-pt-1.raftusercontent.com/page",
                "https://W-1.RAFTUSERCONTENT.COM/page",
                "https://content.raft.build/file",
                "https://CDN.RAFT.BUILD/file",
                "javascript:alert(1)",
                "mailto:hi@raft.build",
            )
        for (url in rejectedOnStaging) {
            assertNull(
                raftAuthenticatedOwnWebPageUrlOrNull(url, stagingBase, blockAppStoreBilling = false),
                "expected rejection for $url",
            )
        }
        // Trailing-dot host on active prod origin is also rejected so browser origin never disagrees.
        assertNull(raftAuthenticatedOwnWebPageUrlOrNull("https://app.raft.build./s/hq/tasks", prodBase, blockAppStoreBilling = false))
        assertNull(raftAuthenticatedOwnWebPageUrlOrNull("https://APP.RAFT.BUILD.:443/s/hq/tasks", prodBase, blockAppStoreBilling = false))
        // Artifact content and CDN hosts are rejected even if misconfigured as activeWebBaseUrl.
        for (hostUrl in listOf("https://w-1.raftusercontent.com", "https://content.raft.build", "https://cdn.raft.build")) {
            assertNull(
                raftAuthenticatedOwnWebPageUrlOrNull(
                    rawUrl = "$hostUrl/index.html",
                    activeWebBaseUrl = hostUrl,
                    blockAppStoreBilling = false,
                ),
                "expected rejection when misconfigured base=$hostUrl",
            )
        }
    }

    @Test
    fun appStoreRestrictedPurchaseDetectorCoversBillingUpgradeRoutesStripeUppercaseBackslashAndPercent2F() {
        val ownBillingUrls =
            listOf(
                "$prodBase/settings/billing",
                "http://app.raft.build/settings/billing",
                "HTTPS://APP.RAFT.BUILD/settings/billing",
                "https://x@app.raft.build/settings/billing",
                "$prodBase/s/hq/settings/billing?upgrade=history_30d&lang=en",
                "$prodBase/settings/%62illing",
                "$prodBase/s/hq/settings/%62illing",
                "$prodBase/./settings/billing",
                "$prodBase/foo/../settings/billing",
                "$prodBase/s/hq/settings/./billing",
            )
        for (url in ownBillingUrls) {
            assertTrue(raftUrlIsOwnBillingPath(url, prodBase), "raftUrlIsOwnBillingPath must match $url")
            assertTrue(raftUrlIsAppStoreRestrictedPurchaseUrl(url, prodBase), "restricted detector must match $url")
            assertTrue(raftInAppBrowserShouldBlockUrl(url, prodBase, appStoreBillingRules = true), "in-app browser must block $url on iOS")
            assertFalse(raftInAppBrowserShouldBlockUrl(url, prodBase, appStoreBillingRules = false), "Android in-app browser allows $url")
        }

        val upgradeAndStripeUrls =
            listOf(
                "$prodBase/servers/srv-123/upgrade",
                "http://app.raft.build/servers/srv-123/upgrade",
                "https://x@app.raft.build/servers/srv-123/upgrade",
                "HTTPS://APP.RAFT.BUILD/servers/srv-123/upgrade",
                "$prodBase/servers/srv-123/UPGRADE",
                "$prodBase/servers/srv-123/%75pgrade",
                "$prodBase/foo/../servers/srv-123/upgrade",
                "$prodBase/s/hq/servers/srv-123/upgrade",
                "$prodBase/s/hq/tasks?upgrade=history_30d",
                "http://app.raft.build/s/hq/tasks?upgrade=history_30d",
                "$prodBase/s/hq/tasks?%75pgrade=general",
                "$prodBase/s/hq/tasks?upgradeServer=srv-123",
                "$prodBase/settings%2Fbilling",
                "$prodBase/s/hq/settings%2fbilling",
                "$prodBase/servers/srv-1%2Fupgrade",
                "$prodBase/settings\\billing",
                "https://app.raft.build\\settings/billing",
                "$prodBase/settings/%5cbilling",
                "$prodBase/servers/srv-1%5Cupgrade",
                "https://checkout.stripe.com/c/pay/cs_live_123",
                "https://checkout.stripe.com\\c/pay/cs_live_123",
                "https://CHECKOUT.STRIPE.COM./c/pay/cs_live_123",
                "https://buy.stripe.com/test_abc123",
                "https://billing.stripe.com/p/session/bps_123",
                "https://invoice.stripe.com/i/acct_1/inv_1",
                "https://pay.stripe.com/p/session/123",
            )
        for (url in upgradeAndStripeUrls) {
            assertTrue(
                raftUrlIsAppStoreRestrictedPurchaseUrl(url, prodBase),
                "restricted detector must catch $url",
            )
            assertFalse(
                raftUrlIsOwnBillingPath(url, prodBase),
                "non-canonical-billing URL must not open native billing screen: $url",
            )
            assertTrue(
                raftInAppBrowserShouldBlockUrl(url, prodBase, appStoreBillingRules = true),
                "in-app browser must block $url on iOS",
            )
        }

        // Safe non-purchase URLs (including non-billing Stripe docs/status and ordinary own-host %2F links) are not flagged.
        for (safeUrl in listOf(
            "$prodBase/artifacts/pt_123",
            "$prodBase/s/hq/tasks",
            "$prodBase/s/hq/docs/a%2Fb",
            "https://docs.stripe.com/api",
            "https://status.stripe.com/",
            "https://stripe.com/docs",
            "https://example.com/settings/billing",
            "https://example.com/servers/1/upgrade",
            "https://notstripe.com/checkout",
        )) {
            assertFalse(raftUrlIsAppStoreRestrictedPurchaseUrl(safeUrl, prodBase), "should not flag $safeUrl")
            assertFalse(raftInAppBrowserShouldBlockUrl(safeUrl, prodBase, appStoreBillingRules = true), "should not block $safeUrl")
        }
    }

    @Test
    fun ownWebLogRedactionKeepsOnlyOriginAndFirstPathSegment() {
        assertEquals(
            "https://app.raft.build/integration-invites",
            raftOwnWebUrlForLog("https://app.raft.build/integration-invites/secret-token-xyz?next=/s/hq#frag"),
        )
        assertEquals(
            "https://app.raft.build/s",
            raftOwnWebUrlForLog("https://app.raft.build/s/hq/settings/account?embed=raft-settings-v1#passkeys"),
        )
        assertEquals(
            "https://app.raft.build/artifacts",
            raftOwnWebUrlForLog("https://app.raft.build/artifacts/pt_secret_123/v/2"),
        )
        assertEquals(
            "https://app.raft.build",
            raftOwnWebUrlForLog("https://app.raft.build/?token=secret"),
        )
        assertEquals(
            "https://app.raft.build/join",
            raftOwnWebUrlForLog("https://user:pass@APP.RAFT.BUILD/join/secret-code"),
        )
        assertEquals(
            "https://app.raft.build/integration-invites",
            raftOwnWebUrlForLog("https://app.raft.build/integration-invites%2Fsecret-token"),
        )
        assertEquals(
            "https://app.raft.build/integration-invites",
            raftOwnWebUrlForLog("https://app.raft.build/integration-invites\\secret-token"),
        )
    }

    @Test
    fun externalOpenIntentUsesNoBounceOnlyForOwnRaftUrlsAndOrdinaryForThirdParty() {
        // Own active origin and other Raft origins need RaftWebPageInBrowser so App Links don't bounce back.
        assertEquals(
            RaftLinkOpenIntent.RaftWebPageInBrowser,
            settingsOwnWebExternalOpenIntent("$prodBase/s/hq/apps", prodBase, prodBase, emptySet()),
        )
        assertEquals(
            RaftLinkOpenIntent.RaftWebPageInBrowser,
            settingsOwnWebExternalOpenIntent("https://open.raft.build/s/hq/apps", prodBase, prodBase, emptySet()),
        )
        // Third-party URLs from #host=open-external follow the user's LinkOpenMode (Ordinary).
        assertEquals(
            RaftLinkOpenIntent.Ordinary,
            settingsOwnWebExternalOpenIntent("https://docs.example.com/guide", prodBase, prodBase, emptySet()),
        )
    }

    @Test
    fun recap2026OpensSignedInInAppOnIosWhileServerPagesStayOutOfTheAllowlist() {
        // Tenny (#wg-mobile-sync:#574): the recap announcement opens signed in inside the app on
        // iOS, not in a signed-out Safari window.
        assertEquals(
            "$prodBase/recap/2026",
            raftAuthenticatedOwnWebPageUrlOrNull(
                rawUrl = "$prodBase/recap/2026",
                activeWebBaseUrl = prodBase,
                embedHostShell = false,
                blockAppStoreBilling = true,
            ),
        )
        for (url in listOf(
            "$prodBase/recap",
            "$prodBase/recap/2025",
            "$prodBase/recap/2026/extra",
            "$prodBase/s/hq/recap/2026",
            "$prodBase/recap/2026?upgrade=history_30d",
            "https://open.raft.build/recap/2026",
        )) {
            assertNull(
                raftAuthenticatedOwnWebPageUrlOrNull(url, prodBase, embedHostShell = false, blockAppStoreBilling = true),
                "must stay out of the iOS in-app page: $url",
            )
        }
    }

    @Test
    fun embeddedPageHandsLinkIntentsToTheAppAndClosesWhenTheRecapLeavesForTheRoot() {
        val recap = "$prodBase/recap/2026"
        // The recap's short-version buttons (web `resolveShortRecapCta`) open native screens, also
        // as the embedded page's address carries them (the embed keeper keeps its params).
        val embed = "embed=raft-settings-v1&shell=host"
        for (opened in listOf(recap, "$recap?$embed")) {
            for ((cta, route) in listOf(
                "$prodBase/servers" to RaftOwnLinkRoute.ServerPicker::class,
                "$prodBase/servers?$embed" to RaftOwnLinkRoute.ServerPicker::class,
                "$prodBase/s/hq/computers?dialog=add-computer" to RaftOwnLinkRoute.SetupDialog::class,
                "$prodBase/s/hq/computers?dialog=create-agent&$embed" to RaftOwnLinkRoute.SetupDialog::class,
                "$prodBase/s/hq/agent/agent-1?intent=dm&draft=hello&$embed" to RaftOwnLinkRoute.AgentDm::class,
                "$prodBase/s/hq/agent/agent-1?intent=dm" to RaftOwnLinkRoute.AgentDm::class,
            )) {
                assertEquals(
                    RaftOwnWebPageNavigation.HandToApp(stripRaftOwnWebPageEmbedParams(cta)),
                    raftOwnWebPageNavigation(opened, cta, prodBase, emptySet()),
                    cta,
                )
                // What the page hands the app (embed params stripped) opens that native destination.
                val handed = stripRaftOwnWebPageEmbedParams(cta)
                assertEquals(route, raftOwnLinkRoute(handed, prodBase, emptySet())?.let { it::class }, handed)
            }
        }
        assertEquals(
            RaftSetupDialogLink("hq", RaftSetupDialog.CreateAgent),
            (raftOwnLinkRoute("$prodBase/s/hq/computers?dialog=create-agent", prodBase, emptySet()) as RaftOwnLinkRoute.SetupDialog).link,
        )
        val dm = (raftOwnLinkRoute("$prodBase/s/hq/agent/agent-1?intent=dm&draft=hello", prodBase, emptySet()) as RaftOwnLinkRoute.AgentDm).link
        assertEquals("hq" to "agent-1", dm.serverSlug to dm.agentId)
        assertEquals("hello", dm.draftPreset?.key)
        // Close button / unavailable recap: `navigate("/")`.
        assertEquals(RaftOwnWebPageNavigation.Close, raftOwnWebPageNavigation(recap, "$prodBase/", prodBase, emptySet()))
        assertEquals(RaftOwnWebPageNavigation.Close, raftOwnWebPageNavigation(recap, prodBase, prodBase, emptySet()))
        // Its own address (any query, embed params, a plain fragment) stays.
        for (same in listOf(
            recap,
            "$recap?embed=raft-settings-v1&shell=host",
            "$recap?sample=full&embed=raft-settings-v1&shell=host",
            "$recap#section-3",
            "$prodBase/recap/2026/",
        )) {
            assertEquals(RaftOwnWebPageNavigation.Stay, raftOwnWebPageNavigation(recap, same, prodBase, emptySet()), same)
        }
        // Another embedded page going to the root is not closed.
        assertEquals(
            RaftOwnWebPageNavigation.Stay,
            raftOwnWebPageNavigation("$prodBase/artifacts/pt_1", "$prodBase/", prodBase, emptySet()),
        )
    }

    @Test
    fun recapClosesWhenAPollingWebViewOnlySeesTheRootRedirectTarget() {
        // iOS / Desktop poll the address every 250 ms: after `navigate("/")` the web root has
        // already replaced it with the server entry or the server picker. None of these may open
        // Safari (iOS) or stay showing the web app (Desktop): the recap closes.
        val recap = "$prodBase/recap/2026?embed=raft-settings-v1&shell=host"
        for (target in listOf(
            "$prodBase/servers/srv_1/upgrade",
            "$prodBase/s/hq",
            "$prodBase/s/hq/tasks",
            "$prodBase/s/hq/channel/ch_1",
            "$prodBase/s/hq/computers",
            "$prodBase/s/hq/agent/agent-1",
            "$prodBase/recap/2025",
        )) {
            assertEquals(RaftOwnWebPageNavigation.Close, raftOwnWebPageNavigation(recap, target, prodBase, emptySet()), target)
        }
        // Other embedded pages keep the old behaviour (left to the page and the iOS allowlist).
        assertEquals(
            RaftOwnWebPageNavigation.Stay,
            raftOwnWebPageNavigation("$prodBase/artifacts/pt_1", "$prodBase/s/hq", prodBase, emptySet()),
        )
    }

    @Test
    fun hostCloseFragmentClosesAnyOwnWebPage() {
        val embed = "embed=raft-settings-v1&shell=host"
        for ((opened, next) in listOf(
            "$prodBase/recap/2026" to "$prodBase/recap/2026?$embed&back=host#host=close",
            "$prodBase/recap/2026" to "$prodBase/recap/2026#host=close",
            "$prodBase/artifacts/pt_1" to "$prodBase/artifacts/pt_1?$embed#host=close",
        )) {
            assertEquals(RaftOwnWebPageNavigation.Close, raftOwnWebPageNavigation(opened, next, prodBase, emptySet()), next)
        }
        // Only the exact fragment: anything else is no close request.
        for (fragment in listOf("host=closed", "host=close&x=1", "xhost=close", "host=open-external&to=x", "")) {
            assertEquals(false, raftOwnWebPageAsksHostClose("$prodBase/recap/2026#$fragment"), fragment)
            assertEquals(
                RaftOwnWebPageNavigation.Stay,
                raftOwnWebPageNavigation("$prodBase/artifacts/pt_1", "$prodBase/artifacts/pt_1#$fragment", prodBase, emptySet()),
                fragment,
            )
        }
        assertEquals(false, raftOwnWebPageAsksHostClose("$prodBase/recap/2026?next=%23host%3Dclose"))
    }

    private fun encodeUriComponent(value: String): String =
        buildString {
            for (byte in value.encodeToByteArray()) {
                val c = byte.toInt().toChar()
                if (c.isLetterOrDigit() && c.code < 0x80 || c in "-_.!~*'()") append(c)
                else append('%').append(((byte.toInt() and 0xff) + 0x100).toString(16).substring(1).uppercase())
            }
        }

    private val recapEmbed = "embed=raft-settings-v1&shell=host"

    @Test
    fun recapIsOpenedDeclaringHostOpenIntentAndNothingElseIs() {
        val opened = "$prodBase/recap/2026?$recapEmbed&back=host&hostOpen=intent"
        for (blockAppStoreBilling in listOf(true, false)) {
            assertEquals(
                opened,
                raftAuthenticatedOwnWebPageUrlOrNull("$prodBase/recap/2026", prodBase, blockAppStoreBilling = blockAppStoreBilling),
            )
            // The render-time re-validation of the route payload builds the same address.
            assertEquals(
                opened,
                resolveSettingsOwnWebViewRenderUrl(
                    JSONObject().apply { put(SETTINGS_WEB_VIEW_TARGET_URL, "$prodBase/recap/2026") },
                    prodBase,
                    blockAppStoreBilling = blockAppStoreBilling,
                ),
            )
        }
        assertTrue(raftOwnWebPageDeclaresHostOpenIntent(opened))
        // An untrusted link cannot smuggle it (or anything else) in: only the app adds it.
        for (smuggled in listOf(
            "$prodBase/recap/2026?hostOpen=intent",
            "$prodBase/recap/2026?back=browser&hostOpen=intent,message&embed=x&shell=y",
            "$prodBase/recap/2026?HostOpen=intent#host=open&to=%2Fservers",
        )) {
            assertEquals(opened, raftAuthenticatedOwnWebPageUrlOrNull(smuggled, prodBase, blockAppStoreBilling = false), smuggled)
        }
        assertEquals(
            "$prodBase/recap/2026",
            raftAuthenticatedOwnWebPageUrlOrNull("$prodBase/recap/2026?back=host&hostOpen=intent", prodBase, embedHostShell = false),
        )
        // Other pages never declare back=host or hostOpen=intent, and smuggled ones are stripped.
        for (other in listOf("$prodBase/artifacts/pt_1", "$prodBase/s/hq/settings/account", "$prodBase/recap/2025")) {
            val built = raftAuthenticatedOwnWebPageUrlOrNull("$other?back=host&hostOpen=intent", prodBase, blockAppStoreBilling = false)
            assertEquals("$other?$recapEmbed", built, other)
            assertFalse(raftOwnWebPageDeclaresHostOpenIntent(built!!), other)
        }
        assertFalse(raftOwnWebPageDeclaresHostOpenIntent("$prodBase/recap/2026?$recapEmbed"))
    }

    @Test
    fun recapOpensChromelessWithFullScreenFixedLightSafeAreaPolicy() {
        val recapUrl = "$prodBase/recap/2026?$recapEmbed&back=host&hostOpen=intent"
        val artifactUrl = "$prodBase/artifacts/pt_1?$recapEmbed"

        assertTrue(raftOwnWebPageIsChromeless(recapUrl))
        assertFalse(raftOwnWebPageIsChromeless(artifactUrl))
        assertEquals(
            WebContainerSafeAreaPolicy(
                applyTop = true,
                applyBottom = true,
                applyHorizontal = true,
                applyIme = true,
                colorMode = WebContainerSafeAreaColorMode.Fixed,
                fallbackBackdropArgb = RAFT_RECAP_2026_SAFE_AREA_BACKDROP_ARGB,
            ),
            raftOwnWebPageSafeAreaPolicy(recapUrl),
        )
        assertNull(raftOwnWebPageSafeAreaPolicy(artifactUrl))
    }

    @Test
    fun recapHostOpenRequestHandsEachShortVersionCtaToTheApp() {
        val opened = "$prodBase/recap/2026?$recapEmbed&hostOpen=intent"
        for ((address, route) in listOf(
            "/servers" to RaftOwnLinkRoute.ServerPicker::class,
            "/s/hq/computers?dialog=add-computer" to RaftOwnLinkRoute.SetupDialog::class,
            "/s/hq/computers?dialog=create-agent" to RaftOwnLinkRoute.SetupDialog::class,
            "/s/hq/agent/agent-1?intent=dm&draft=hello" to RaftOwnLinkRoute.AgentDm::class,
            "/s/hq/agent/agent-1?intent=dm" to RaftOwnLinkRoute.AgentDm::class,
        )) {
            val next = "$opened#host=open&to=${encodeUriComponent(address)}"
            val target = "$prodBase$address"
            assertEquals(
                RaftOwnWebPageNavigation.HandToApp(target, hostOpen = true),
                raftOwnWebPageNavigation(opened, next, prodBase, emptySet()),
                address,
            )
            assertEquals(route, raftOwnLinkRoute(target, prodBase, emptySet())?.let { it::class }, address)
            // The page's keeper may have rewritten the query (comma encoded) before the hash is set.
            val rewritten = "$prodBase/recap/2026?hostOpen=intent%2Cmessage&$recapEmbed#host=open&to=${encodeUriComponent(address)}"
            assertEquals(
                RaftOwnWebPageNavigation.HandToApp(target, hostOpen = true),
                raftOwnWebPageNavigation("$prodBase/recap/2026?hostOpen=intent%2Cmessage&$recapEmbed", rewritten, prodBase, emptySet()),
                address,
            )
        }
        val dialog = raftOwnLinkRoute("$prodBase/s/hq/computers?dialog=add-computer", prodBase, emptySet()) as RaftOwnLinkRoute.SetupDialog
        assertEquals(RaftSetupDialogLink("hq", RaftSetupDialog.AddComputer), dialog.link)
        // Staging resolves against its own origin.
        assertEquals(
            RaftOwnWebPageNavigation.HandToApp("$stagingBase/servers", hostOpen = true),
            raftOwnWebPageNavigation(
                "$stagingBase/recap/2026?$recapEmbed&hostOpen=intent",
                "$stagingBase/recap/2026?$recapEmbed&hostOpen=intent#host=open&to=%2Fservers",
                stagingBase,
                emptySet(),
            ),
        )
    }

    @Test
    fun recapHostOpenRequestRejectsAnythingButANativeIntentOnItsOwnOrigin() {
        val opened = "$prodBase/recap/2026?$recapEmbed&hostOpen=intent"
        val rejected =
            listOf(
                encodeUriComponent("https://evil.example/servers"),
                encodeUriComponent("$prodBase/servers"),
                encodeUriComponent("https://app.raft.build.evil.example/servers"),
                encodeUriComponent("//evil.example/servers"),
                encodeUriComponent("/\\evil.example/servers"),
                encodeUriComponent("\\servers"),
                encodeUriComponent("javascript:alert(1)"),
                encodeUriComponent("servers"),
                encodeUriComponent("/s/hq/settings"),
                encodeUriComponent("/servers/x/upgrade"),
                encodeUriComponent("/settings/billing"),
                encodeUriComponent("/s/hq/channel/ch_1?msg=m1"),
                encodeUriComponent("/s/hq/computers"),
                encodeUriComponent("/recap/2026"),
                encodeUriComponent("/servers\n"),
                encodeUriComponent("/servers#x"),
                encodeUriComponent("/@evil.example/servers"),
                // Encoded twice, raw (not encodeURIComponent output), malformed, empty.
                encodeUriComponent(encodeUriComponent("/servers")),
                "/servers",
                "%2Fs%2Fhq%2Fcomputers?dialog=add-computer",
                "%2Fservers+",
                "%2Fservers&x=1",
                "%E0%A4%A",
                "",
            )
        for (to in rejected) {
            val next = "$opened#host=open&to=$to"
            assertNull(raftOwnWebPageHostOpenIntentTarget(next, prodBase, emptySet()), to)
            assertEquals(RaftOwnWebPageNavigation.Stay, raftOwnWebPageNavigation(opened, next, prodBase, emptySet()), to)
        }
        // A page not declared with `hostOpen=intent` is not heard: another embedded page, or the
        // recap opened without it.
        val servers = "#host=open&to=%2Fservers"
        assertEquals(
            RaftOwnWebPageNavigation.Stay,
            raftOwnWebPageNavigation("$prodBase/artifacts/pt_1?$recapEmbed", "$prodBase/artifacts/pt_1?$recapEmbed$servers", prodBase, emptySet()),
        )
        assertEquals(
            RaftOwnWebPageNavigation.Stay,
            raftOwnWebPageNavigation("$prodBase/recap/2026?$recapEmbed", "$prodBase/recap/2026?$recapEmbed$servers", prodBase, emptySet()),
        )
        // `#host=close` still closes a declared recap.
        assertEquals(RaftOwnWebPageNavigation.Close, raftOwnWebPageNavigation(opened, "$opened#host=close", prodBase, emptySet()))
    }
}
