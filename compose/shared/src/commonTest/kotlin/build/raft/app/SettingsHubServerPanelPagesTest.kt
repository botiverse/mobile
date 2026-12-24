package build.raft.app

import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RECAP_2026_FEATURE_FLAG_KEY
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.settings.SettingsDestinationAccount
import build.raft.app.settings.SettingsDestinationAppAuthorizations
import build.raft.app.settings.SettingsDestinationComputers
import build.raft.app.settings.SettingsDestinationConnectedApps
import build.raft.app.settings.SettingsDestinationRecap2026
import build.raft.app.settings.SettingsDestinationStorage
import build.raft.app.settings.SettingsWidePick
import build.raft.app.settings.settingsHomeRowKeys
import build.raft.app.settings.settingsRecap2026Enabled
import build.raft.app.settings.settingsWidePick
import build.raft.app.shell.RaftAppDestination
import build.raft.app.shell.RaftServerMenuEntry
import build.raft.app.shell.raftServerMenuEntriesFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * artin 2026-11-05 (dm task #17) + botiverse/slock #16572 + #17260: Settings › Applications is
 * removed on both phone and wide (Apps lives on its own tab/rail destination `/s/<slug>/apps`),
 * and a member's connected accounts & link previews live in Settings › App authorizations ("On
 * {server}" group, visible to every member including guests). Computers is on the server panel on
 * phone and stays in Workspace settings on wide.
 */
class SettingsHubServerPanelPagesTest {
    @Test
    fun phoneAndWideHaveNoApplicationsRowAndKeepAppAuthorizationsForEveryone() {
        val member = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = true)
        assertFalse(SettingsDestinationComputers in member)
        assertFalse(SettingsDestinationConnectedApps in member)
        assertTrue(SettingsDestinationAppAuthorizations in member)
        // The app's own row stays: Storage (the former Mobile page is part of Appearance).
        assertTrue(SettingsDestinationStorage in member)

        val guest =
            settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = true, guest = true)
        assertFalse(SettingsDestinationComputers in guest)
        assertFalse(SettingsDestinationConnectedApps in guest)
        assertTrue(SettingsDestinationAppAuthorizations in guest)
        assertEquals(member, guest)

        val wideMember = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = false)
        assertTrue(SettingsDestinationComputers in wideMember)
        assertFalse(SettingsDestinationConnectedApps in wideMember)
        assertTrue(SettingsDestinationAppAuthorizations in wideMember)

        val wideGuest = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = false, guest = true)
        assertFalse(SettingsDestinationConnectedApps in wideGuest)
        assertTrue(SettingsDestinationAppAuthorizations in wideGuest)
    }

    @Test
    fun thePhoneServerPanelOpensComputersAndApps() {
        val phone = raftServerMenuEntriesFor(RaftServerMenuEntry.entries, wide = false, guest = false)
        assertTrue(RaftServerMenuEntry.Computers in phone)
        assertTrue(RaftServerMenuEntry.Apps in phone)
        assertEquals(RaftServerMenuEntry.Apps, RaftServerMenuEntry.fromKey(RaftAppDestination.Apps.id))
    }

    @Test
    fun recap2026RowIsHiddenByDefaultAndOpensFullScreenWhenFlagEnabled() {
        val defaultPhone = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = true)
        val defaultWide = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = false)
        assertFalse(SettingsDestinationRecap2026 in defaultPhone)
        assertFalse(SettingsDestinationRecap2026 in defaultWide)

        val enabledPhone = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = true, recap2026 = true)
        val enabledWide = settingsHomeRowKeys(hasThemeServer = true, serverPanelPages = false, recap2026 = true)
        assertEquals(1, enabledPhone.indexOf(SettingsDestinationRecap2026))
        assertEquals(SettingsDestinationAccount, enabledPhone[0])
        assertEquals(1, enabledWide.indexOf(SettingsDestinationRecap2026))
        // Recap opens as a full-screen in-app web page over the shell on wide layouts too.
        assertEquals(SettingsWidePick.Push, settingsWidePick(SettingsDestinationRecap2026))

        val flags =
            SharedServerFeatureFlags(
                api =
                    object : RaftFeatureFlagsApi {
                        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                            HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[]}""")
                    }
            )
        assertFalse(settingsRecap2026Enabled(flags, null))
        assertFalse(settingsRecap2026Enabled(flags, ""))
        assertFalse(settingsRecap2026Enabled(flags, "srv-1"))
        assertEquals("recap_2026_v0", RECAP_2026_FEATURE_FLAG_KEY)
    }
}
