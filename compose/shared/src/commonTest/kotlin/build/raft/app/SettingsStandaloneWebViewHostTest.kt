package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.app.accepts
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE
import build.raft.app.settings.SettingsWebViewBackAction
import build.raft.app.settings.SettingsWebViewHeaderTitleState
import build.raft.app.settings.SettingsWebViewNavigationAuthority
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.settings.settingsWebViewAudioCaptureAllowedOrigin
import build.raft.app.settings.settingsWebViewBackAction
import build.raft.app.settings.settingsWebViewPageData
import build.raft.app.settings.settingsWebViewSafeAreaPolicy
import build.raft.app.settings.settingsWebViewSurfaceFromPageData
import build.raft.app.thread.accepts
import build.raft.app.compat.json.JSONObject
import build.raft.webcontainer.WebContainerHostWindowInsets
import build.raft.webcontainer.WebContainerResolvedSafeArea
import build.raft.webcontainer.WebContainerSafeAreaColorMode
import build.raft.webcontainer.resolveWebContainerSafeAreaPadding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsStandaloneWebViewHostTest {
    @Test
    fun everySettingsWebSurfaceUsesTheSinglePageRoute() {
        SettingsWebViewSurface.entries.forEach { surface ->
            val pageData =
                settingsWebViewPageData(
                    surface = surface,
                    storeScope =
                        RaftShellStoreScope.create(
                            shellInstanceId = "shell-${surface.diagnosticsName}",
                            initialServerId = "server-1",
                        ),
                )

            assertEquals(SETTINGS_WEB_VIEW_PAGE, pageData.optString("pageName"))
            assertEquals(surface.diagnosticsName, pageData.optString(SETTINGS_WEB_VIEW_SURFACE))
            assertEquals(surface, settingsWebViewSurfaceFromPageData(pageData))
        }
    }

    @Test
    fun unknownOrMissingSurfaceFailsClosed() {
        assertNull(settingsWebViewSurfaceFromPageData(JSONObject()))
        assertNull(
            settingsWebViewSurfaceFromPageData(
                JSONObject().put(SETTINGS_WEB_VIEW_SURFACE, "unknown"),
            ),
        )
    }

    @Test
    fun backUsesWebHistoryBeforeClosingThePage() {
        assertEquals(
            SettingsWebViewBackAction.NavigateWebHistory,
            settingsWebViewBackAction(canGoBack = true),
        )
        assertEquals(
            SettingsWebViewBackAction.ClosePage,
            settingsWebViewBackAction(canGoBack = false),
        )
    }

    @Test
    fun legacyComputersSurfaceStillResolvesSoOldRoutesRenderTheNativePage() {
        val pageData =
            settingsWebViewPageData(
                surface = SettingsWebViewSurface.Computers,
                storeScope = RaftShellStoreScope.create(shellInstanceId = "shell-legacy-computers"),
            ).put(SETTINGS_COMPUTER_ID, "machine-42")

        assertEquals(SettingsWebViewSurface.Computers, settingsWebViewSurfaceFromPageData(pageData))
        assertEquals("machine-42", pageData.optString(SETTINGS_COMPUTER_ID))
    }

    @Test
    fun detachedWebViewGenerationCannotPublishALateTitle() {
        val authority = SettingsWebViewNavigationAuthority()
        val oldOwner = authority.acquire()
        val oldLoadingState =
            SettingsWebViewHeaderTitleState()
                .accept(
                    owner = oldOwner,
                    candidate = "Old Agent",
                    navigationIsLoading = true,
                )
        authority.release(oldOwner)

        assertEquals(false, authority.accepts(oldOwner))

        val currentOwner = authority.acquire()
        val currentCommittedState =
            oldLoadingState.accept(
                owner = currentOwner,
                candidate = "",
                navigationIsLoading = false,
            )

        assertEquals(false, authority.accepts(oldOwner))
        assertEquals(true, authority.accepts(currentOwner))
        assertEquals("Computers", currentCommittedState.displayTitle("Computers"))
    }

    @Test
    fun settingsWebViewAudioCaptureAllowedOriginRequiresOwnRaftOriginLock() {
        assertEquals(
            "https://app.raft.build",
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = true,
                mainFrameOrigin = "https://app.raft.build",
                webBaseUrl = "https://app.raft.build/",
            ),
        )
        assertEquals(
            "https://raft-app-staging.botiverse.dev",
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = true,
                mainFrameOrigin = "https://raft-app-staging.botiverse.dev",
                webBaseUrl = "https://raft-app-staging.botiverse.dev",
            ),
        )
        // Unlocked settings surfaces (Billing, Administration, IM Bridges, Account Deletion) fail closed.
        assertNull(
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = false,
                mainFrameOrigin = "https://app.raft.build",
                webBaseUrl = "https://app.raft.build",
            ),
        )
        // Non-Raft hosts (e.g. Hands Release Notes) fail closed even when origin-locked.
        assertNull(
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = true,
                mainFrameOrigin = "https://hands.raft.build",
                webBaseUrl = "https://app.raft.build",
            ),
        )
        // Blank/missing webBaseUrl and Artifact content hosts fail closed.
        assertNull(
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = true,
                mainFrameOrigin = "https://app.raft.build",
                webBaseUrl = "   ",
            ),
        )
        assertNull(
            settingsWebViewAudioCaptureAllowedOrigin(
                lockToWebOrigin = true,
                mainFrameOrigin = "https://abc.w.raftusercontent.com",
                webBaseUrl = "https://abc.w.raftusercontent.com",
            ),
        )
    }

    @Test
    fun settingsWebViewSafeAreaPolicyCoversPushedDockedAndFloatingPhoneTabHosts() {
        // Standard pushed Settings web page (e.g. App authorizations) reserves bottom, horizontal
        // landscape cutouts, and IME while leaving top to RaftTopPageHeader.
        val pushed = settingsWebViewSafeAreaPolicy(phoneTabRoot = false, phoneTabWebViewBottomInset = null)
        assertFalse(pushed.applyTop)
        assertTrue(pushed.applyBottom)
        assertTrue(pushed.applyHorizontal)
        assertTrue(pushed.applyIme)
        assertEquals(0f, pushed.extraBottomDp)
        assertEquals(WebContainerSafeAreaColorMode.AutoFromPage, pushed.colorMode)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 21f, leftDp = 59f, rightDp = 59f),
            resolveWebContainerSafeAreaPadding(
                policy = pushed,
                hostInsets = WebContainerHostWindowInsets(topDp = 0f, bottomDp = 21f, leftDp = 59f, rightDp = 59f),
                platformAppliesNativeAndroidInsets = false,
            ),
        )

        // Docked phone bottom tab: AppShell reserves the bar below this page while IME is closed,
        // so applyBottom is off while IME lifting and landscape horizontal cutouts remain active.
        val dockedTab = settingsWebViewSafeAreaPolicy(phoneTabRoot = true, phoneTabWebViewBottomInset = 0.dp)
        assertFalse(dockedTab.applyBottom)
        assertTrue(dockedTab.applyHorizontal)
        assertTrue(dockedTab.applyIme)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 0f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = dockedTab,
                hostInsets = WebContainerHostWindowInsets(bottomDp = 34f, imeBottomDp = 0f),
            ),
        )
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 310f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = dockedTab,
                hostInsets = WebContainerHostWindowInsets(bottomDp = 34f, imeBottomDp = 310f),
            ),
        )

        // Floating overlay phone bottom tab: reserves bottomSafeArea + overlay clearance closed,
        // and lifts cleanly to IME without stacking the dock height above the keyboard.
        val floatingTab =
            settingsWebViewSafeAreaPolicy(
                phoneTabRoot = true,
                phoneTabWebViewBottomInset = 56.dp,
                bottomContentPadding = 8.dp,
            )
        assertTrue(floatingTab.applyBottom)
        assertEquals(64f, floatingTab.extraBottomDp)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 98f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = floatingTab,
                hostInsets = WebContainerHostWindowInsets(bottomDp = 34f, imeBottomDp = 0f),
            ),
        )
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 310f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = floatingTab,
                hostInsets = WebContainerHostWindowInsets(bottomDp = 34f, imeBottomDp = 310f),
            ),
        )
    }
}
