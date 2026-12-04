package build.raft.app

import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.settings.SettingsWebViewDocumentTitleResolution
import build.raft.app.settings.SettingsWebViewHeaderTitleState
import build.raft.app.settings.settingsBillingWebViewSpec
import build.raft.app.settings.settingsMarketplaceDocumentTitleResolution
import build.raft.app.settings.settingsMarketplaceWebViewSpec
import build.raft.app.settings.settingsMarketplaceWebViewUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsMarketplaceWebViewTest {
    @Test
    fun marketplaceUrlCarriesInstalledAppQueryWhenProvided() {
        val session = marketplaceSession()

        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps&installed_app=stamp-app",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, installedAppId = "stamp-app", isDesktop = false)
        )
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps&installed_app=app%2F1%26b%3D2",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, installedAppId = " app/1&b=2 ", isDesktop = false)
        )
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, installedAppId = "   ", isDesktop = false)
        )
        assertEquals(
            "https://app.raft.build/settings/integrations?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session = null, isDesktop = false)
        )
    }

    @Test
    fun marketplaceUrlEmitsHostBarAppsOnlyOnMobileNotDesktop() {
        val session = marketplaceSession()

        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, isDesktop = false)
        )
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, isDesktop = true)
        )
        val expectedDefaultHostBar = if (raftPlatformIsDesktop()) "" else "&hostBar=apps"
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app$expectedDefaultHostBar",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session)
        )
    }

    @Test
    fun marketplaceUrlCarriesMcpAppAndAccountQueryWhenProvided() {
        val session = marketplaceSession()

        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps&mcp_app=mcp-linear",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, mcpAppId = "mcp-linear", isDesktop = false)
        )
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps&mcp_app=mcp-linear&mcp_account=shared",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, mcpAppId = "mcp-linear", mcpAccountParam = "shared", isDesktop = false)
        )
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps&mcp_app=mcp%2F1&mcp_account=acc%2F2%26x%3D1",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, mcpAppId = " mcp/1 ", mcpAccountParam = " acc/2&x=1 ", isDesktop = false)
        )
        // mcp_account is omitted when mcp_app is blank or null.
        assertEquals(
            "https://app.raft.build/s/workspace/apps?embed=raft-settings-v1&shell=host&hostOpen=app&hostBar=apps",
            settingsMarketplaceWebViewUrl("https://app.raft.build/", session, mcpAppId = "   ", mcpAccountParam = "shared", isDesktop = false)
        )
        val spec = settingsMarketplaceWebViewSpec(mcpAppId = "mcp-linear", mcpAccountParam = "shared")
        assertTrue(spec.lockToWebOrigin)
        assertTrue(spec.opensAppEntries)
        assertTrue(spec.headerFollowsDocumentTitle)
    }

    @Test
    fun marketplaceSpecLocksMainFrameToRaftWebOriginAndEnablesAppEntriesOnlyThere() {
        assertTrue(settingsMarketplaceWebViewSpec.lockToWebOrigin)
        assertTrue(settingsMarketplaceWebViewSpec.opensAppEntries)
        assertTrue(settingsMarketplaceWebViewSpec.headerFollowsDocumentTitle)
        assertTrue(settingsMarketplaceWebViewSpec("stamp-app").lockToWebOrigin)
        assertTrue(settingsMarketplaceWebViewSpec("stamp-app").opensAppEntries)
        assertTrue(settingsMarketplaceWebViewSpec("stamp-app").headerFollowsDocumentTitle)
        assertFalse(settingsBillingWebViewSpec.lockToWebOrigin)
        assertFalse(settingsBillingWebViewSpec.opensAppEntries)
        assertFalse(settingsBillingWebViewSpec.headerFollowsDocumentTitle)
    }

    @Test
    fun marketplaceDocumentTitleFollowsAppDetailAndResetsToAppsOnList() {
        val resolver = settingsMarketplaceWebViewSpec.resolveDocumentTitle
        assertEquals(SettingsWebViewDocumentTitleResolution.Ignore, settingsMarketplaceDocumentTitleResolution("   "))
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Ignore,
            settingsMarketplaceDocumentTitleResolution("https://app.raft.build/s/workspace/apps?embed=raft-settings-v1"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Ignore,
            settingsMarketplaceDocumentTitleResolution("app.raft.build/s/workspace/apps"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Ignore,
            settingsMarketplaceDocumentTitleResolution("about:blank"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.ResetToFallback,
            settingsMarketplaceDocumentTitleResolution("Raft"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Accept("Hands"),
            settingsMarketplaceDocumentTitleResolution("Hands — Raft"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Accept("Notion"),
            settingsMarketplaceDocumentTitleResolution("Notion - Raft"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Accept("Raft"),
            settingsMarketplaceDocumentTitleResolution("Raft — Raft"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Accept("Build / Test"),
            settingsMarketplaceDocumentTitleResolution("Build / Test"),
        )
        assertEquals(
            SettingsWebViewDocumentTitleResolution.Accept("hands.build"),
            settingsMarketplaceDocumentTitleResolution("hands.build"),
        )

        // End-to-end state machine: initial load -> open detail -> switch detail -> close back to list.
        var state = SettingsWebViewHeaderTitleState()
        state = state.accept("app.raft.build/s/workspace/apps", navigationIsLoading = true, owner = 1L, resolveTitle = resolver)
        assertEquals("Apps", state.displayTitle("Apps"))
        state = state.accept("Raft", navigationIsLoading = false, owner = 1L, resolveTitle = resolver)
        assertEquals("Apps", state.displayTitle("Apps"))
        state = state.accept("Hands — Raft", navigationIsLoading = false, owner = 1L, resolveTitle = resolver)
        assertEquals("Hands", state.displayTitle("Apps"))
        state = state.accept("", navigationIsLoading = false, owner = 1L, resolveTitle = resolver)
        assertEquals("Hands", state.displayTitle("Apps"))
        state = state.accept("Notion", navigationIsLoading = false, owner = 1L, resolveTitle = resolver)
        assertEquals("Notion", state.displayTitle("Apps"))
        state = state.accept("Raft", navigationIsLoading = false, owner = 1L, resolveTitle = resolver)
        assertEquals("Apps", state.displayTitle("Apps"))
    }

    private fun marketplaceSession() =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@example.test", displayName = "User"),
            accessToken = "access",
            refreshToken = "native-refresh-secret",
            selectedServerId = "server-1",
            selectedServerSlug = "workspace",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Workspace", slug = "workspace"))
        )
}
