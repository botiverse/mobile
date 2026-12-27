package build.raft.app

import build.raft.app.data.RaftShellStoreScope
import build.raft.app.settings.RELEASE_NOTES_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_PAGE
import build.raft.app.settings.SETTINGS_LABS_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE_KEY
import build.raft.app.settings.SETTINGS_STORAGE_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SettingsDestinationAccount
import build.raft.app.settings.SettingsDestinationComputers
import build.raft.app.settings.SettingsDestinationConnectedApps
import build.raft.app.settings.SettingsDestinationDocumentation
import build.raft.app.settings.SettingsDestinationHandsFeedback
import build.raft.app.settings.SettingsDestinationLabs
import build.raft.app.settings.SettingsDestinationRecap2026
import build.raft.app.settings.SettingsDestinationReleaseNotes
import build.raft.app.settings.SettingsDestinationStorage
import build.raft.app.settings.SettingsNativeDetailPage
import build.raft.app.settings.settingsHomeRowKeys
import build.raft.app.settings.settingsReleaseNotesAvailable
import build.raft.app.settings.settingsWebViewHandlesBack
import build.raft.app.settings.settingsWideBackReturnsToDefault
import build.raft.app.settings.settingsWideOpensInPane
import build.raft.app.settings.settingsWideSectionPage
import build.raft.app.settings.settingsWideSelectedKey
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Wide Settings right-pane Navigation 3 sub-stack routing (SettingsWidePane.kt, #proj-mobile:#774 PR 4):
 * every in-app Settings section (including Feedback, Computers, Release Notes, Labs, WebViews, and
 * all native detail pages including Developer) opens in the right pane rather than covering the rail.
 */
class SettingsWideSplitTest {
    private val rows = settingsHomeRowKeys(hasThemeServer = true)

    @Test
    fun pickedInPaneSectionsShowAndHighlightInSidebar() {
        val appearance = SettingsNativeDetailPage.Appearance.key
        assertTrue(settingsWideOpensInPane(appearance))
        assertEquals(appearance, settingsWideSelectedKey(appearance, rows))
        assertEquals(SettingsDestinationComputers, settingsWideSelectedKey(SettingsDestinationComputers, rows))
    }

    @Test
    fun feedbackOpensInRightPaneSubStackInsteadOfCoveringRail() {
        val scope = RaftShellStoreScope.create("shell-wide-feedback")
        assertTrue(settingsWideOpensInPane(SettingsDestinationHandsFeedback))
        assertEquals(SettingsDestinationHandsFeedback, settingsWideSelectedKey(SettingsDestinationHandsFeedback, rows))
        val page = settingsWideSectionPage(SettingsDestinationHandsFeedback, scope)
        assertNotNull(page)
        assertEquals(SETTINGS_FEEDBACK_TICKETS_PAGE, page.first)
    }

    @Test
    fun externalDocumentationAndChromelessRecapStayOutsideRightPane() {
        val scope = RaftShellStoreScope.create("shell-wide-non-pane")
        assertFalse(settingsWideOpensInPane(SettingsDestinationDocumentation))
        assertFalse(settingsWideOpensInPane(SettingsDestinationRecap2026))
        assertNull(settingsWideSectionPage(SettingsDestinationDocumentation, scope))
        assertNull(settingsWideSectionPage(SettingsDestinationRecap2026, scope))
        assertEquals(SettingsDestinationAccount, settingsWideSelectedKey(SettingsDestinationDocumentation, rows))
        assertEquals(SettingsDestinationAccount, settingsWideSelectedKey(SettingsDestinationRecap2026, rows))
    }

    @Test
    fun releaseNotesRowOnlyWhereThePlatformHasAHandsApp() {
        assertTrue(settingsReleaseNotesAvailable("raft-android"))
        assertFalse(settingsReleaseNotesAvailable(""))
        assertFalse(SettingsDestinationReleaseNotes in settingsHomeRowKeys(hasThemeServer = true, releaseNotes = false))
        assertEquals(
            settingsHomeRowKeys(hasThemeServer = true, releaseNotes = true) - SettingsDestinationReleaseNotes,
            settingsHomeRowKeys(hasThemeServer = true, releaseNotes = false),
        )
    }

    @Test
    fun webSectionInPaneHandlesBackOnlyForWebHistoryAtDepthOne() {
        assertTrue(settingsWebViewHandlesBack(wideDetail = false, canGoBack = false))
        assertFalse(settingsWebViewHandlesBack(wideDetail = true, canGoBack = false))
        assertTrue(settingsWebViewHandlesBack(wideDetail = true, canGoBack = true))
    }

    @Test
    fun aSectionThatIsNoLongerARowFallsBackToTheDefault() {
        val noTheme = settingsHomeRowKeys(hasThemeServer = false)
        assertEquals(SettingsDestinationAccount, settingsWideSelectedKey(SettingsNativeDetailPage.Theme.key, noTheme))
        assertNull(settingsWideSelectedKey(null, emptyList()))
    }

    @Test
    fun backReturnsToTheDefaultSectionOnlyFromAnother() {
        assertFalse(settingsWideBackReturnsToDefault(null, rows))
        assertFalse(settingsWideBackReturnsToDefault(SettingsDestinationAccount, rows))
        assertTrue(settingsWideBackReturnsToDefault(SettingsNativeDetailPage.Notifications.key, rows))
        assertTrue(settingsWideBackReturnsToDefault(SettingsDestinationStorage, rows))
        assertTrue(settingsWideBackReturnsToDefault(SettingsDestinationHandsFeedback, rows))
    }

    @Test
    fun everyInPaneSectionAndEveryNativeDetailPageResolvesARootPage() {
        val scope = RaftShellStoreScope.create("shell-wide-settings")
        assertEquals(SETTINGS_ACCOUNT_PAGE, settingsWideSectionPage(SettingsDestinationAccount, scope)?.first)
        assertEquals(SETTINGS_STORAGE_PAGE, settingsWideSectionPage(SettingsDestinationStorage, scope)?.first)
        assertEquals(SETTINGS_COMPUTERS_PAGE, settingsWideSectionPage(SettingsDestinationComputers, scope)?.first)
        assertEquals(SETTINGS_LABS_PAGE, settingsWideSectionPage(SettingsDestinationLabs, scope)?.first)
        assertEquals(SETTINGS_FEEDBACK_TICKETS_PAGE, settingsWideSectionPage(SettingsDestinationHandsFeedback, scope)?.first)
        assertEquals(RELEASE_NOTES_PAGE, settingsWideSectionPage(SettingsDestinationReleaseNotes, scope)?.first)
        val notifications = settingsWideSectionPage(SettingsNativeDetailPage.Notifications.key, scope)
        assertEquals(SETTINGS_NATIVE_DETAIL_PAGE, notifications?.first)
        assertEquals("notifications", notifications?.second?.optString(SETTINGS_NATIVE_DETAIL_PAGE_KEY))
        // Developer and every other native detail page resolve without a hardcoded allowlist.
        val developer = settingsWideSectionPage(SettingsNativeDetailPage.Developer.key, scope)
        assertEquals(SETTINGS_NATIVE_DETAIL_PAGE, developer?.first)
        assertEquals(SettingsNativeDetailPage.Developer.key, developer?.second?.optString(SETTINGS_NATIVE_DETAIL_PAGE_KEY))
        assertTrue(settingsWideOpensInPane(SettingsNativeDetailPage.Developer.key))
        // Rail Apps and phone Apps tab still resolve the Apps WebView page through settingsWideSectionPage.
        assertFalse(SettingsDestinationConnectedApps in rows)
        assertEquals(SETTINGS_WEB_VIEW_PAGE, settingsWideSectionPage(SettingsDestinationConnectedApps, scope)?.first)
    }
}
