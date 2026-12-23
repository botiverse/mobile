package build.raft.app

import build.raft.app.data.StoredAuthServer
import build.raft.app.settings.RaftSettingsLinkTarget
import build.raft.app.settings.SettingsDestinationAccount
import build.raft.app.settings.SettingsDestinationAdministration
import build.raft.app.settings.SettingsDestinationAppAuthorizations
import build.raft.app.settings.SettingsDestinationBilling
import build.raft.app.settings.SettingsDestinationComputers
import build.raft.app.settings.SettingsDestinationConnectedApps
import build.raft.app.settings.SettingsDestinationHandsFeedback
import build.raft.app.settings.SettingsDestinationImBridges
import build.raft.app.settings.SettingsNativeDetailPage
import build.raft.app.settings.parseRaftSettingsLink
import build.raft.app.settings.raftSettingsLinkTarget
import build.raft.app.shell.RaftLinkOpenIntent
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Raft web Settings links open the in-app Settings page instead of the browser. */
class RaftSettingsLinkTest {
    private val prod = "https://app.raft.build"
    private val staging = "https://staging.raft.build"
    private val noAppHosts = emptySet<String>()
    private val servers =
        listOf(
            StoredAuthServer(id = "srv-hq", name = "HQ", slug = "hq"),
            StoredAuthServer(id = "srv-lab", name = "Lab", slug = "lab"),
        )

    private fun parse(url: String, configured: String? = null) =
        parseRaftSettingsLink(url, configuredWebUrl = configured, appHosts = noAppHosts)

    private fun key(url: String, configured: String? = null) = parse(url, configured)?.destinationKey

    @Test
    fun everyMappedWebTabOpensItsInAppPage() {
        val expected =
            mapOf(
                "account" to SettingsDestinationAccount,
                "language-region" to SettingsNativeDetailPage.LanguageRegion.key,
                "appearance" to SettingsNativeDetailPage.Appearance.key,
                "notifications" to SettingsNativeDetailPage.Notifications.key,
                "browser" to SettingsNativeDetailPage.Notifications.key,
                "theme" to SettingsNativeDetailPage.Theme.key,
                "server-notifications" to SettingsNativeDetailPage.ServerNotifications.key,
                "server" to SettingsNativeDetailPage.Server.key,
                "billing" to SettingsDestinationBilling,
                "administration" to SettingsDestinationAdministration,
                "moderation" to SettingsDestinationAdministration,
                "im-bridges" to SettingsDestinationImBridges,
                "app-authorizations" to SettingsDestinationAppAuthorizations,
                "authorized-accounts" to SettingsDestinationAppAuthorizations,
                "applications" to SettingsDestinationConnectedApps,
                "integrations" to SettingsDestinationConnectedApps,
                "mcp" to SettingsDestinationConnectedApps,
                "mcp-servers" to SettingsDestinationConnectedApps,
                "computers" to SettingsDestinationComputers,
                "about" to SettingsNativeDetailPage.About.key,
                "feedback" to SettingsDestinationHandsFeedback,
            )
        for ((tab, page) in expected) {
            assertEquals(page, key("$prod/settings/$tab"), tab)
            assertEquals(page, key("$prod/s/hq/settings/$tab"), tab)
            val link = parse("$prod/s/hq/settings/$tab")
            assertEquals("hq", link?.serverSlug, tab)
            assertEquals(tab, link?.webTab, tab)
        }
    }

    @Test
    fun feedbackSubRoutesMapToFeedbackListDestination() {
        for (url in listOf(
            "$prod/settings/feedback/new",
            "$prod/s/hq/settings/feedback/new",
            "$prod/settings/feedback/ticket/11111111-2222-4333-8444-555555555555",
            "$prod/s/hq/settings/feedback/ticket/11111111-2222-4333-8444-555555555555",
        )) {
            val link = assertNotNull(parse(url), url)
            assertEquals(SettingsDestinationHandsFeedback, link.destinationKey, url)
            assertEquals("feedback", link.webTab, url)
        }
    }

    @Test
    fun accountLoginSecurityBlocksOpenTheInAppAccountAtTheirRow() {
        for ((url, anchor) in listOf(
            "$prod/settings/account#two-step" to "two-step",
            "$prod/s/hq/settings/account#two-step" to "two-step",
            "$prod/settings/account#passkeys" to "passkeys",
            "$prod/s/hq/settings/account#passkeys" to "passkeys",
            "$prod/settings/account#signed-in-devices" to "signed-in-devices",
            "$prod/s/hq/settings/account#signed-in-devices" to "signed-in-devices",
        )) {
            val link = assertNotNull(parse(url), url)
            assertEquals(SettingsDestinationAccount, link.destinationKey, url)
            assertEquals(anchor, link.inAppAnchor, url)
        }
    }

    @Test
    fun accountLinkToABlockTheAppLacksStaysAWebLink() {
        assertNull(parse("$prod/s/hq/settings/account?x=1#something-new"))
        // An empty fragment names no block.
        assertEquals(SettingsDestinationAccount, key("$prod/settings/account#"))
        assertNull(parse("$prod/settings/account#")?.inAppAnchor)
        // Other tabs open at their top whatever block they name.
        assertEquals(SettingsNativeDetailPage.Theme.key, key("$prod/s/hq/settings/theme?x=1#y"))
        assertNull(parse("$prod/s/hq/settings/theme?x=1#y")?.inAppAnchor)
    }

    @Test
    fun unknownOrUnmappedSubPageOpensSettingsHome() {
        for (url in listOf(
            "$prod/settings/unknown-section",
            "$prod/s/hq/settings/labs",
            "$prod/s/hq/settings/providers",
            "$prod/s/hq/settings/shared-links",
            "$prod/settings",
            "$prod/s/hq/settings/",
        )) {
            val link = assertNotNull(parse(url), url)
            assertNull(link.destinationKey, url)
        }
        assertEquals("unknown-section", parse("$prod/settings/unknown-section")?.webTab)
    }

    @Test
    fun onlyRaftOwnOriginsAreSettingsLinks() {
        assertEquals(SettingsNativeDetailPage.Theme.key, key("https://open.raft.build/settings/theme"))
        // Staging: only as the configured environment web URL.
        assertEquals(SettingsNativeDetailPage.Theme.key, key("$staging/s/hq/settings/theme", configured = staging))
        assertNull(parse("$staging/s/hq/settings/theme"))
        assertEquals(
            SettingsNativeDetailPage.Theme.key,
            parseRaftSettingsLink("https://raft.build/settings/theme", appHosts = setOf("raft.build"))?.destinationKey,
        )
        for (url in listOf(
            "https://example.com/settings/theme",
            "https://app.raft.build.evil.example/settings/theme",
            "http://app.raft.build/settings/theme",
            "https://user@app.raft.build/settings/theme",
            "/settings/theme",
        )) {
            assertNull(parse(url), url)
        }
    }

    @Test
    fun serverSlugIsRespected() {
        val current = raftSettingsLinkTarget(parse("$prod/s/hq/settings/theme")!!, "srv-hq", servers)
        assertEquals(RaftSettingsLinkTarget(null, SettingsNativeDetailPage.Theme.key), current)
        val other = raftSettingsLinkTarget(parse("$prod/s/LAB/settings/theme")!!, "srv-hq", servers)
        assertEquals(RaftSettingsLinkTarget("srv-lab", SettingsNativeDetailPage.Theme.key), other)
        val none = raftSettingsLinkTarget(parse("$prod/settings/account")!!, "srv-hq", servers)
        assertEquals(RaftSettingsLinkTarget(null, SettingsDestinationAccount), none)
        assertNull(raftSettingsLinkTarget(parse("$prod/s/elsewhere/settings/theme")!!, "srv-hq", servers))
        // slock #16572: a guest's /settings/applications opens App authorizations.
        val guestServers = listOf(StoredAuthServer(id = "srv-guest", name = "Guest", slug = "guest", role = "guest"))
        assertEquals(
            RaftSettingsLinkTarget(null, SettingsDestinationAppAuthorizations),
            raftSettingsLinkTarget(parse("$prod/s/guest/settings/applications")!!, "srv-guest", guestServers),
        )
        assertEquals(
            RaftSettingsLinkTarget(null, SettingsDestinationAppAuthorizations),
            raftSettingsLinkTarget(parse("$prod/s/guest/settings/authorized-accounts")!!, "srv-guest", guestServers),
        )
    }

    private fun action(href: String, webBase: String = prod) =
        announcementLinkAction(href, webBase, currentServerId = "srv-hq", servers = servers, appHosts = noAppHosts)

    @Test
    fun announcementTwoStepLinkOpensTheInAppLoginSecurityGroup() {
        // dm:@artin #97: the passkey announcement's button lands on Account › Login & security
        // (#proj-mobile:#121), whose rows open the web section in the system browser.
        for ((href, webBase) in listOf(
            "/settings/account#two-step" to prod,
            "$prod/s/hq/settings/account#two-step" to prod,
            "/settings/account#two-step" to staging,
        )) {
            val opened = assertIs<AnnouncementLinkAction.OpenSettings>(action(href, webBase = webBase), href)
            assertEquals(RaftSettingsLinkTarget(null, SettingsDestinationAccount), opened.target, href)
            assertEquals("two-step", opened.link.inAppAnchor, href)
        }
        assertEquals("passkeys", assertIs<AnnouncementLinkAction.OpenSettings>(action("/settings/account#passkeys")).link.inAppAnchor)
        // A block the app does not have is still Raft's web page, in a browser.
        val unknown = AnnouncementLinkAction.OpenUrl("$prod/s/hq/settings/account#unknown-block", raftWebPage = true)
        assertEquals(unknown, action("/settings/account#unknown-block"))
        assertEquals(RaftLinkOpenIntent.RaftWebPage, unknown.openIntent)
    }

    @Test
    fun announcementRelativeLinksTakeTheCurrentServer() {
        assertEquals("$prod/s/hq/settings/theme", resolveAnnouncementLink("/settings/theme", prod, "hq"))
        assertEquals("$prod/settings/theme", resolveAnnouncementLink("/settings/theme", prod, null))
        assertEquals("$prod/s/lab/settings/theme", resolveAnnouncementLink("/s/lab/settings/theme", prod, "hq"))
        assertEquals("$prod/s/hq?open=apps", resolveAnnouncementLink("?open=apps", prod, "hq"))
        assertEquals("$prod/s/hq", resolveAnnouncementLink("/", prod, "hq"))
    }

    @Test
    fun announcementRecapIsATopLevelPageAndLinkIntentsOpenNatively() {
        // slock #19568: `/recap/2026` is not a server page.
        assertEquals("$prod/recap/2026", resolveAnnouncementLink("/recap/2026", prod, "hq"))
        assertEquals(AnnouncementLinkAction.OpenUrl("$prod/recap/2026", raftWebPage = true), action("/recap/2026"))
        // slock #19569: the intents open as ordinary links, which the app's own-link routing takes.
        assertEquals(
            AnnouncementLinkAction.OpenUrl("$prod/s/hq/computers?dialog=add-computer", raftWebPage = false),
            action("/computers?dialog=add-computer"),
        )
        assertEquals(
            AnnouncementLinkAction.OpenUrl("$prod/s/hq?dialog=create-agent", raftWebPage = false),
            action("?dialog=create-agent"),
        )
        val dm = assertIs<AnnouncementLinkAction.OpenUrl>(action("/agent/agent-1?intent=dm&draft=hello"))
        assertEquals(RaftLinkOpenIntent.Ordinary, dm.openIntent)
        // Any other dialog stays Raft's web page.
        assertEquals(RaftLinkOpenIntent.RaftWebPage, assertIs<AnnouncementLinkAction.OpenUrl>(action("/computers?dialog=other")).openIntent)
    }
}
