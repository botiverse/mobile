package build.raft.webcontainer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebContainerSafeAreaTest {
    @Test
    fun parseCssColorSupportsRgbRgbaSlashHexHslAndKeywords() {
        // Raft Default Light & Dark layer-sidebar / layer-canvas tokens.
        assertEquals(0xFFFFFAEF.toInt(), parseWebContainerCssColorToOpaqueArgb("rgb(255, 250, 239)"))
        assertEquals(0xFF0D0D0B.toInt(), parseWebContainerCssColorToOpaqueArgb("rgb(13, 13, 11)"))
        assertEquals(0xFF1B1B19.toInt(), parseWebContainerCssColorToOpaqueArgb("rgba(27, 27, 25, 1)"))
        // CSS Color 4 space + slash syntax and percentage channels.
        assertEquals(0xFFFFFAEF.toInt(), parseWebContainerCssColorToOpaqueArgb("rgb(255 250 239 / 100%)"))
        assertEquals(0xFFFF0080.toInt(), parseWebContainerCssColorToOpaqueArgb("rgb(100% 0% 50% / 1)"))
        // Hex formats.
        assertEquals(0xFFFFFFFF.toInt(), parseWebContainerCssColorToOpaqueArgb("#fff"))
        assertEquals(0xFFFFFFFF.toInt(), parseWebContainerCssColorToOpaqueArgb("#ffff"))
        assertEquals(0xFF1B1B19.toInt(), parseWebContainerCssColorToOpaqueArgb("#1b1b19"))
        assertEquals(0xFF1B1B19.toInt(), parseWebContainerCssColorToOpaqueArgb("#1b1b19ff"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("#abcd"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("#1b1b1980"))
        // HSL / HSLA formats.
        assertEquals(0xFFFF0000.toInt(), parseWebContainerCssColorToOpaqueArgb("hsl(0, 100%, 50%)"))
        assertEquals(0xFF00FF00.toInt(), parseWebContainerCssColorToOpaqueArgb("hsl(120 100% 50% / 1)"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("hsla(240, 100%, 50%, 0.5)"))
        // Named keywords & transparent/invalid rejections.
        assertEquals(0xFFFFFFFF.toInt(), parseWebContainerCssColorToOpaqueArgb("white"))
        assertEquals(0xFF000000.toInt(), parseWebContainerCssColorToOpaqueArgb("black"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("transparent"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("none"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("rgba(0, 0, 0, 0)"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("rgba(255, 255, 255, 0.4)"))
        assertNull(parseWebContainerCssColorToOpaqueArgb(""))
        assertNull(parseWebContainerCssColorToOpaqueArgb("oklch(0.98 0.01 90)"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("rgb(1, 2)"))
        assertNull(parseWebContainerCssColorToOpaqueArgb("#12345"))
    }

    @Test
    fun decodeProbeHandlesAndroidJsonQuotedAndIosRawStrings() {
        val androidRaw = "\"rgb(255, 250, 239)|rgb(27, 27, 25)\""
        assertEquals(
            WebPageSafeAreaColors(topArgb = 0xFFFFFAEF.toInt(), bottomArgb = 0xFF1B1B19.toInt()),
            decodeWebContainerSafeAreaColorProbe(androidRaw),
        )

        val iosRaw = "rgb(13,13,11)|rgb(27,27,25)"
        assertEquals(
            WebPageSafeAreaColors(topArgb = 0xFF0D0D0B.toInt(), bottomArgb = 0xFF1B1B19.toInt()),
            decodeWebContainerSafeAreaColorProbe(iosRaw),
        )

        assertEquals(
            WebPageSafeAreaColors(topArgb = 0xFF0D0D0B.toInt(), bottomArgb = null),
            decodeWebContainerSafeAreaColorProbe("rgb(13,13,11)|"),
        )
        assertEquals(
            WebPageSafeAreaColors(topArgb = null, bottomArgb = 0xFFFFFFFF.toInt()),
            decodeWebContainerSafeAreaColorProbe("|rgb(255,255,255)"),
        )
        assertEquals(WebPageSafeAreaColors.Unspecified, decodeWebContainerSafeAreaColorProbe(null))
        assertEquals(WebPageSafeAreaColors.Unspecified, decodeWebContainerSafeAreaColorProbe("null"))
        assertEquals(WebPageSafeAreaColors.Unspecified, decodeWebContainerSafeAreaColorProbe("\"\""))
        assertEquals(WebPageSafeAreaColors.Unspecified, decodeWebContainerSafeAreaColorProbe("malformed"))
    }

    @Test
    fun resolveColorsHonorsPrePaintFallbackAutoSamplingAndFixedMode() {
        val lightSidebar = 0xFFFFFAEF.toInt()
        val darkSidebar = 0xFF0D0D0B.toInt()
        val darkCanvas = 0xFF1B1B19.toInt()

        // Pre-first-paint falls back to fallbackBackdropArgb -> configBackgroundArgb -> opaque white.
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
                policy = WebContainerSafeAreaPolicy.FullScreen.copy(fallbackBackdropArgb = darkSidebar),
                sampled = WebPageSafeAreaColors.Unspecified,
                configBackgroundArgb = darkCanvas,
            ),
        )
        assertEquals(
            0xFFFFFFFF.toInt() to 0xFFFFFFFF.toInt(),
            resolveWebContainerSafeAreaColors(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                sampled = WebPageSafeAreaColors.Unspecified,
                configBackgroundArgb = 0,
            ),
        )

        // AutoFromPage uses sampled top and bottom independently, cross-falling back when only one edge is known.
        assertEquals(
            darkSidebar to darkCanvas,
            resolveWebContainerSafeAreaColors(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                sampled = WebPageSafeAreaColors(topArgb = darkSidebar, bottomArgb = darkCanvas),
                configBackgroundArgb = lightSidebar,
            ),
        )
        assertEquals(
            darkSidebar to darkSidebar,
            resolveWebContainerSafeAreaColors(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                sampled = WebPageSafeAreaColors(topArgb = darkSidebar, bottomArgb = null),
                configBackgroundArgb = lightSidebar,
            ),
        )

        // Fixed mode ignores sampled page colors.
        assertEquals(
            lightSidebar to lightSidebar,
            resolveWebContainerSafeAreaColors(
                policy = WebContainerSafeAreaPolicy.FullScreen.copy(colorMode = WebContainerSafeAreaColorMode.Fixed),
                sampled = WebPageSafeAreaColors(topArgb = darkSidebar, bottomArgb = darkCanvas),
                configBackgroundArgb = lightSidebar,
            ),
        )
    }

    @Test
    fun luminanceCheckClassifiesLightAndDarkBackdrops() {
        assertTrue(isWebContainerColorLight(0xFFFFFFFF.toInt()))
        assertTrue(isWebContainerColorLight(0xFFFFFAEF.toInt()))
        assertFalse(isWebContainerColorLight(0xFF0D0D0B.toInt()))
        assertFalse(isWebContainerColorLight(0xFF1B1B19.toInt()))
        assertFalse(isWebContainerColorLight(0xFF000000.toInt()))
    }

    @Test
    fun resolvePaddingProtectsAllEdgesAcrossIosAndAndroidModes() {
        // Policy None produces zero gutters everywhere.
        val portraitHost = WebContainerHostWindowInsets(topDp = 59f, bottomDp = 34f, leftDp = 0f, rightDp = 0f, imeBottomDp = 0f)
        assertEquals(
            WebContainerResolvedSafeArea.Zero,
            resolveWebContainerSafeAreaPadding(WebContainerSafeAreaPolicy.None, portraitHost),
        )

        // FullScreen on iOS portrait: reserves status bar top + home indicator bottom.
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 59f, bottomDp = 34f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                hostInsets = portraitHost,
                platformAppliesNativeAndroidInsets = false,
            ),
        )

        // FullScreen on iOS landscape with Dynamic Island + keyboard open.
        val iosLandscapeIme =
            WebContainerHostWindowInsets(topDp = 0f, bottomDp = 21f, leftDp = 59f, rightDp = 59f, imeBottomDp = 240f)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 240f, leftDp = 59f, rightDp = 59f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.FullScreen,
                hostInsets = iosLandscapeIme,
                platformAppliesNativeAndroidInsets = false,
            ),
        )

        // Android M139-M143 (NativeImeHostNavBar): keeps static navBar + extraBottom + horizontal, ignores IME.
        val androidLandscapeIme =
            WebContainerHostWindowInsets(topDp = 32f, bottomDp = 48f, leftDp = 44f, rightDp = 16f, imeBottomDp = 300f)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 48f, leftDp = 44f, rightDp = 16f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.BelowNativeTopBar,
                hostInsets = androidLandscapeIme,
                androidInsetMode = WebContainerAndroidInsetMode.NativeImeHostNavBar,
                platformAppliesNativeAndroidInsets = true,
            ),
        )

        // Android M144+ (NativeImeAndBottomSystemBars): Chromium owns navBar + IME; horizontal & extraBottom stay.
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 56f, leftDp = 44f, rightDp = 16f),
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.BelowNativeTopBar.copy(extraBottomDp = 56f),
                hostInsets = androidLandscapeIme,
                androidInsetMode = WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars,
                platformAppliesNativeAndroidInsets = true,
            ),
        )

        // Floating phone tab dock (extraBottomDp = 56): clears bottomSafeArea + 56 closed, lifts to IME when open.
        val floatingDockPolicy = WebContainerSafeAreaPolicy.BelowNativeTopBar.copy(extraBottomDp = 56f)
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 90f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = floatingDockPolicy,
                hostInsets = portraitHost,
                platformAppliesNativeAndroidInsets = false,
            ),
        )
        assertEquals(
            WebContainerResolvedSafeArea(topDp = 0f, bottomDp = 336f, leftDp = 0f, rightDp = 0f),
            resolveWebContainerSafeAreaPadding(
                policy = floatingDockPolicy,
                hostInsets = portraitHost.copy(imeBottomDp = 336f),
                platformAppliesNativeAndroidInsets = false,
            ),
        )

        // Non-finite or negative values sanitize to 0.
        assertEquals(
            WebContainerResolvedSafeArea.Zero,
            resolveWebContainerSafeAreaPadding(
                policy = WebContainerSafeAreaPolicy.FullScreen.copy(extraBottomDp = Float.NaN),
                hostInsets =
                    WebContainerHostWindowInsets(
                        topDp = -10f,
                        bottomDp = Float.NEGATIVE_INFINITY,
                        leftDp = Float.NaN,
                        rightDp = -2f,
                        imeBottomDp = -5f,
                    ),
            ),
        )
    }

    @Test
    fun imeViewportScrollTrackerDetectsInstantAndAnimatedKeyboardShrinkWithoutRotationFalsePositives() {
        val tracker = WebContainerImeViewportScrollTracker()
        // Zero / initial layout passes never fire.
        assertFalse(tracker.onLayout(0.0, 0.0))
        assertFalse(tracker.onLayout(402.0, 790.0))
        assertFalse(tracker.onLayout(402.0, 790.0))

        // Animated 60fps keyboard shrink accumulates against peakHeightPt and fires once >= 80pt.
        assertFalse(tracker.onLayout(402.0, 760.0))
        assertFalse(tracker.onLayout(402.0, 720.0))
        assertTrue(tracker.onLayout(402.0, 700.0))
        assertTrue(tracker.onLayout(402.0, 454.0))
        // Repeated layout at settled shrunk height does not keep re-firing.
        assertFalse(tracker.onLayout(402.0, 454.0))

        // Keyboard dismiss grows height back to peak without firing.
        assertFalse(tracker.onLayout(402.0, 620.0))
        assertFalse(tracker.onLayout(402.0, 790.0))

        // Instant single-step keyboard shrink fires immediately.
        assertTrue(tracker.onLayout(402.0, 454.0))

        // Orientation change (width changes) resets peak height and never fires.
        assertFalse(tracker.onLayout(874.0, 360.0))
        assertTrue(tracker.onLayout(874.0, 180.0))

        // Reset clears previous peak so next layout acts as initial.
        tracker.reset()
        assertFalse(tracker.onLayout(402.0, 454.0))
        assertTrue(WEB_CONTAINER_SCROLL_FOCUSED_INPUT_SCRIPT.contains("scrollIntoView"))
        assertTrue(WEB_CONTAINER_SCROLL_FOCUSED_INPUT_SCRIPT.contains("activeElement"))
    }
}
