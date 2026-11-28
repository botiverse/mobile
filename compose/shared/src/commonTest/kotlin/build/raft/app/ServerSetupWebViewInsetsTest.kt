package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.webcontainer.WebContainerAndroidInsetMode
import build.raft.webcontainer.WebContainerHostWindowInsets
import build.raft.webcontainer.WebContainerResolvedSafeArea
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import build.raft.webcontainer.WebPageSafeAreaColors
import build.raft.webcontainer.resolveWebContainerSafeAreaColors
import build.raft.webcontainer.resolveWebContainerSafeAreaPadding
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Unified native safe-area contract for `/s/:slug/onboarding` across Android and iOS:
 * - Both Android and iOS reserve top status-bar / Dynamic Island clearance at the container layer
 *   so scrolled onboarding content or keyboard transitions never slide beneath the status bar
 *   (`#wg-mobile-sync:#376`).
 * - Pre-paint safe-area backdrop uses `layerSidebar` (`bg-layer-sidebar`) and transitions seamlessly
 *   to live sampled page colors after paint.
 */
class ServerSetupWebViewInsetsTest {
    @Test
    fun bothAndroidAndIosKeepTheSetupPageBelowTheStatusBar() {
        // Android (hostPadsWebView = true).
        assertEquals(24.dp, serverSetupWebViewTopInset(statusBarTop = 24.dp, hostPadsWebView = true))
        // iOS (hostPadsWebView = false): must STILL reserve top safe area so scrolled web content never
        // slides behind the status bar / Dynamic Island clock.
        assertEquals(59.dp, serverSetupWebViewTopInset(statusBarTop = 59.dp, hostPadsWebView = false))
        assertEquals(0.dp, serverSetupWebViewTopInset(statusBarTop = (-8).dp, hostPadsWebView = false))

        assertEquals(126, raftArtifactViewerWebBottomInsetPx(imeBottomPx = 0, navigationBarBottomPx = 126, hostPadsWebView = true))
        // Keyboard up: the IME inset already covers the navigation bar.
        assertEquals(800, raftArtifactViewerWebBottomInsetPx(imeBottomPx = 800, navigationBarBottomPx = 126, hostPadsWebView = true))
    }

    @Test
    fun fullScreenContainerPolicyReservesAllSafeEdgesAndSamplesSidebarBackdrop() {
        val iosPortrait = WebContainerHostWindowInsets(topDp = 59f, bottomDp = 34f, leftDp = 0f, rightDp = 0f, imeBottomDp = 0f)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 59f, bottomDp = 34f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                hostInsets = iosPortrait,
                androidInsetMode = WebContainerAndroidInsetMode.HostHandled,
                platformAppliesNativeAndroidInsets = false,
            ),
        )
        // iOS keyboard open: bottom expands cleanly to clear IME while top stays protected.
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 59f, bottomDp = 336f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                hostInsets = iosPortrait.copy(imeBottomDp = 336f),
                androidInsetMode = WebContainerAndroidInsetMode.HostHandled,
                platformAppliesNativeAndroidInsets = false,
            ),
        )
        // Landscape Dynamic Island cutouts reserved on both physical edges.
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 21f, leftDp = 59f, rightDp = 59f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                hostInsets = WebContainerHostWindowInsets(topDp = 0f, bottomDp = 21f, leftDp = 59f, rightDp = 59f),
                platformAppliesNativeAndroidInsets = false,
            ),
        )
        // Pre-paint fallback matches bg-layer-sidebar (#FFFAEF light / #0D0D0B dark); post-paint follows page.
        val lightSidebar = 0xFFFFFAEF.toInt()
        val darkSidebar = 0xFF0D0D0B.toInt()
        assertEquals(
            lightSidebar to lightSidebar,
            resolveWebContainerSafeAreaColors(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                sampled = WebPageSafeAreaColors.Unspecified,
                configBackgroundArgb = lightSidebar,
            ),
        )
        assertEquals(
            darkSidebar to darkSidebar,
            resolveWebContainerSafeAreaColors(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                sampled = WebPageSafeAreaColors(topArgb = darkSidebar, bottomArgb = darkSidebar),
                configBackgroundArgb = lightSidebar,
            ),
        )
    }
}
