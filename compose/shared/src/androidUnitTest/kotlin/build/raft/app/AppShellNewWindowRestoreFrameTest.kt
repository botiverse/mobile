package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shell.AppShellNewWindowRestoreFrame
import build.raft.app.shell.AppShellRestoreFrameSkeletonTestTag
import build.raft.app.shell.AppShellRestoreFrameTestTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The restore frame in light and dark (clean canvas, head on the frame layer, tab bar, no skeleton flash).
 * Record on CI (`record_screenshots=true`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppShellNewWindowRestoreFrameScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun activityTabLight() = capture("app-shell.new-window-restore.activity", RaftAppAppearance.Light)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            InPage(zeroSafeArea = true) {
                AppShellNewWindowRestoreFrame(RaftAdaptivePaneState(), selectedTab = "activity")
            }
        }
}

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppShellNewWindowRestoreFrameUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun restoreFrameRendersCleanShellChromeWithoutSkeletonPlaceholders() {
        runRobolectricComposeUiTest {
            setContent {
                InPage(zeroSafeArea = true) {
                    AppShellNewWindowRestoreFrame(RaftAdaptivePaneState(), selectedTab = "activity")
                }
            }

            waitForIdle()
            onNodeWithTag(AppShellRestoreFrameTestTag).assertIsDisplayed()
            val activityLabels = onAllNodesWithText("Activity")
            activityLabels.assertCountEquals(2)
            activityLabels[0].assertIsDisplayed()
            activityLabels[1].assertIsDisplayed()
            onNodeWithTag(AppShellRestoreFrameSkeletonTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

        // Verify the rendered body area between the header and the bottom tab bar is a single uniform canvas fill.
        RaftRobolectricScreenshot.render(
            appearance = RaftAppAppearance.Light,
            activities = activities,
            content = {
                InPage(zeroSafeArea = true) {
                    AppShellNewWindowRestoreFrame(RaftAdaptivePaneState(), selectedTab = "activity")
                }
            },
        ) { _, bitmap ->
            val reference = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
            for (yRatio in listOf(0.20f, 0.35f, 0.50f, 0.65f)) {
                for (xRatio in listOf(0.10f, 0.30f, 0.50f, 0.75f)) {
                    val x = (bitmap.width * xRatio).toInt()
                    val y = (bitmap.height * yRatio).toInt()
                    assertEquals(reference, bitmap.getPixel(x, y), "expected clean canvas at ($x, $y)")
                }
            }
        }
    }
}

@Composable
private fun InPage(zeroSafeArea: Boolean = false, content: @Composable () -> Unit) {
    val pager =
        remember {
            object : Pager() {}.apply {
                pageData = PageData(JSONObject().apply { if (zeroSafeArea) put("slockVisualZeroSafeArea", true) })
            }
        }
    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { RaftDesignSystemTheme(content) }
}
