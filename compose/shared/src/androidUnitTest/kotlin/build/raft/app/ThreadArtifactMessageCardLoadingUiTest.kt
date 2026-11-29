package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftMaskFadeLength
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactFacts
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactScreenshot
import build.raft.app.data.ArtifactScreenshotReader
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ArtifactCardCoverPendingTestTag
import build.raft.app.thread.ArtifactCardLoadingCoverTestTag
import build.raft.app.thread.ArtifactCardLoadingMetaTestTag
import build.raft.app.thread.ArtifactCardLoadingTitleTestTag
import build.raft.app.thread.ArtifactMessageCard
import build.raft.app.thread.LocalArtifactScreenshotReader
import build.raft.app.thread.ThreadArtifactMessageRefsContent
import build.raft.app.thread.ThreadArtifactMessageRefsView
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Web `artifactMessageCardLoading.behavior.test.tsx` parity (slock #17429, #wg-mobile-sync:#385):
 * the Artifact message card loading skeleton reserves the 16:10 cover picture box via the same
 * framing as loaded screenshot cards so the card does not jump when its summary resolves.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ThreadArtifactMessageCardLoadingUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType
    private var previousAppearance = RaftAppThemeState.appearance

    @BeforeTest
    fun setUpLocale() {
        previousLocale = StringDesc.localeType
        previousAppearance = RaftAppThemeState.appearance
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDownLocale() {
        StringDesc.localeType = previousLocale
        RaftAppThemeState.apply(previousAppearance)
    }

    private fun pendingScreenshotReader(): ArtifactScreenshotReader {
        val never = CompletableDeferred<ByteArray?>()
        return object : ArtifactScreenshotReader {
            override fun kept(cardId: String, fileId: String): ByteArray? = null
            override suspend fun read(cardId: String, fileId: String): ByteArray? = never.await()
        }
    }

    private fun singleLineCardWithPendingScreenshot(): ArtifactSummary =
        ArtifactSummary(
            id = "pt_0b6e0f7e-1c1a-4c4e-9a65-0f5e2b1d7a11",
            title = "Q3 report",
            description = null,
            kind = ArtifactKind.Html,
            version = 1,
            pinned = false,
            latestVersion = 1,
            home = ArtifactHome.Server,
            authorName = "Lagoon",
            updatedAt = null,
            facts = ArtifactFacts(sizeBytes = 24_000),
            screenshot = ArtifactScreenshot(desktop = "of_d1", phone = "of_p1"),
            excerpt = null,
        )

    @Test
    fun compactLoadingSkeletonMatchesPendingScreenshotCardHeightAndOrdering() =
        runRobolectricComposeUiTest {
            val reader = pendingScreenshotReader()
            val summary = singleLineCardWithPendingScreenshot()
            var measuredDensity = Density(1f)
            setContent {
                measuredDensity = LocalDensity.current
                CompositionLocalProvider(LocalArtifactScreenshotReader provides reader) {
                    RaftDesignSystemTheme {
                        Column {
                            Box(Modifier.width(360.dp).testTag("loading-card")) {
                                ThreadArtifactMessageRefsContent(
                                    view = ThreadArtifactMessageRefsView.Loading,
                                    onOpen = {},
                                    skeletonAnimated = false,
                                )
                            }
                            Box(Modifier.width(360.dp).testTag("loaded-card")) {
                                ArtifactMessageCard(
                                    summary = summary,
                                    onOpen = {},
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()

            val titleNode = onNodeWithTag(ArtifactCardLoadingTitleTestTag, useUnmergedTree = true).fetchSemanticsNode()
            val coverNode = onNodeWithTag(ArtifactCardLoadingCoverTestTag, useUnmergedTree = true).fetchSemanticsNode()
            val metaNode = onNodeWithTag(ArtifactCardLoadingMetaTestTag, useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(titleNode.boundsInRoot.bottom <= coverNode.boundsInRoot.top)
            assertTrue(coverNode.boundsInRoot.bottom <= metaNode.boundsInRoot.top)
            // No top or bottom hairlines on the cover frame (#proj-mobile:8518431c): 8dp gap above
            // cover and 0px rule between cover and meta line.
            assertEquals(
                with(measuredDensity) { 8.dp.roundToPx() },
                (coverNode.boundsInRoot.top - titleNode.boundsInRoot.bottom).roundToInt(),
                "expected 8dp gap above cover with no top hairline",
            )
            assertEquals(
                0,
                (metaNode.boundsInRoot.top - coverNode.boundsInRoot.bottom).roundToInt(),
                "expected no bottom hairline between cover and meta line",
            )

            val loadingCardNode = onNodeWithTag("loading-card").fetchSemanticsNode()
            val loadedCardNode = onNodeWithTag("loaded-card").fetchSemanticsNode()
            val loadedCoverNode = onNodeWithTag(ArtifactCardCoverPendingTestTag, useUnmergedTree = true).fetchSemanticsNode()

            assertEquals(loadedCoverNode.size.height, coverNode.size.height)
            // Allow at most 8dp font-metrics/includeFontPadding variance on the 2 text lines; without the
            // reserved 16:10 cover box the jump is >= 128dp.
            val maxTextTolerancePx = with(measuredDensity) { 8.dp.roundToPx() }
            val compactDeltaPx = abs(loadedCardNode.size.height - loadingCardNode.size.height)
            assertTrue(
                compactDeltaPx <= maxTextTolerancePx,
                "compact card height delta=$compactDeltaPx px exceeds ${maxTextTolerancePx}px (loaded=${loadedCardNode.size.height}, loading=${loadingCardNode.size.height})",
            )

            val hasLoadingAnnouncement =
                onNodeWithTag("loading-card", useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .children
                    .any { child ->
                        SemanticsProperties.ContentDescription in child.config &&
                            child.config[SemanticsProperties.ContentDescription].any { it.contains("Loading", ignoreCase = true) }
                    }
            assertTrue(hasLoadingAnnouncement, "loading placeholder should announce loading content description")
        }

    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h900dp-mdpi")
    fun wideLoadingSkeletonMatchesWidePendingScreenshotCardHeightAndUsesTallCap() =
        runRobolectricComposeUiTest {
            val reader = pendingScreenshotReader()
            val summary = singleLineCardWithPendingScreenshot()
            var measuredDensity = Density(1f)
            setContent {
                measuredDensity = LocalDensity.current
                CompositionLocalProvider(LocalArtifactScreenshotReader provides reader) {
                    RaftDesignSystemTheme {
                        Column {
                            Box(Modifier.width(440.dp).testTag("loading-card")) {
                                ThreadArtifactMessageRefsContent(
                                    view = ThreadArtifactMessageRefsView.Loading,
                                    onOpen = {},
                                    skeletonAnimated = false,
                                )
                            }
                            Box(Modifier.width(440.dp).testTag("loaded-card")) {
                                ArtifactMessageCard(
                                    summary = summary,
                                    onOpen = {},
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()

            val loadingCoverNode = onNodeWithTag(ArtifactCardLoadingCoverTestTag, useUnmergedTree = true).fetchSemanticsNode()
            val loadedCoverNode = onNodeWithTag(ArtifactCardCoverPendingTestTag, useUnmergedTree = true).fetchSemanticsNode()
            val loadingCardNode = onNodeWithTag("loading-card").fetchSemanticsNode()
            val loadedCardNode = onNodeWithTag("loaded-card").fetchSemanticsNode()

            assertEquals(loadedCoverNode.size.height, loadingCoverNode.size.height)
            val maxTextTolerancePx = with(measuredDensity) { 8.dp.roundToPx() }
            val wideDeltaPx = abs(loadedCardNode.size.height - loadingCardNode.size.height)
            assertTrue(
                wideDeltaPx <= maxTextTolerancePx,
                "wide card height delta=$wideDeltaPx px exceeds ${maxTextTolerancePx}px (loaded=${loadedCardNode.size.height}, loading=${loadingCardNode.size.height})",
            )
            // Wide cap is 192dp (vs compact 120dp); at mdpi/1x+ density 192dp is strictly taller than 120dp.
            assertTrue(loadingCoverNode.size.height > 120, "wide loading cover should use 192dp cap, got ${loadingCoverNode.size.height}px")
        }

    @Test
    fun coverFrameFadesBottom24dpToCardBackgroundInLightTheme() = verifyCoverFrameBottomFade(RaftAppAppearance.Light)

    @Test
    fun coverFrameFadesBottom24dpToCardBackgroundInDarkTheme() = verifyCoverFrameBottomFade(RaftAppAppearance.Dark)

    private fun verifyCoverFrameBottomFade(appearance: RaftAppAppearance) =
        runRobolectricComposeUiTest {
            RaftAppThemeState.apply(appearance)
            var measuredDensity = Density(1f)
            var fillMuted = Color.Unspecified
            var layerCard = Color.Unspecified
            setContent {
                measuredDensity = LocalDensity.current
                RaftDesignSystemTheme {
                    fillMuted = RaftTheme.colors.fillMuted
                    layerCard = RaftTheme.colors.layerCard
                    Box(Modifier.width(360.dp)) {
                        ThreadArtifactMessageRefsContent(
                            view = ThreadArtifactMessageRefsView.Loading,
                            onOpen = {},
                            skeletonAnimated = false,
                        )
                    }
                }
            }
            waitForIdle()

            val coverBounds = onNodeWithTag(ArtifactCardLoadingCoverTestTag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val pixels = onRoot().captureToImage().toPixelMap()
            val sampleX = coverBounds.center.x.roundToInt()
            val fadePx = with(measuredDensity) { RaftMaskFadeLength.toPx() }
            val topY = (coverBounds.top + with(measuredDensity) { 2.dp.toPx() }).roundToInt()
            val aboveFadeY = (coverBounds.bottom - fadePx - with(measuredDensity) { 2.dp.toPx() }).roundToInt()
            val midFadeY = (coverBounds.bottom - fadePx / 2f).roundToInt()
            val bottomY = coverBounds.bottom.roundToInt() - 1

            assertColorClose(fillMuted, pixels[sampleX, topY], 0.008f, "$appearance top edge must stay opaque (no top fade)")
            assertColorClose(fillMuted, pixels[sampleX, aboveFadeY], 0.008f, "$appearance cover body above bottom 24dp must stay opaque")

            val midPixel = pixels[sampleX, midFadeY]
            val lowRed = minOf(fillMuted.red, layerCard.red)
            val highRed = maxOf(fillMuted.red, layerCard.red)
            assertTrue(
                midPixel.red > lowRed + 0.01f && midPixel.red < highRed - 0.01f,
                "$appearance midpoint of bottom 24dp fade should blend fillMuted ($fillMuted) into layerCard ($layerCard), got $midPixel",
            )
            assertColorClose(layerCard, pixels[sampleX, bottomY], 0.01f, "$appearance bottom edge must fade to card background ($layerCard)")
        }

    private fun assertColorClose(expected: Color, actual: Color, tolerance: Float, label: String) {
        val dr = abs(expected.red - actual.red)
        val dg = abs(expected.green - actual.green)
        val db = abs(expected.blue - actual.blue)
        assertTrue(
            dr <= tolerance && dg <= tolerance && db <= tolerance,
            "$label: expected $expected (tol=$tolerance), got $actual",
        )
    }
}
