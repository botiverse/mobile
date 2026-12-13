package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RaftBannerNarrowWidthTest {
    @Test
    fun closableBannerSurvivesZeroAndNarrowWidthsWithoutNegativeLayoutWidth() =
        runComposeUiTest {
            var containerWidth by mutableStateOf(0.dp)
            var bannerSize by mutableStateOf(RaftBannerSize.Md)
            var dismissCount = 0

            setContent {
                RaftTheme(
                    appearance = RaftAppearance.Light,
                    systemDark = false,
                    scale = RaftScale.Compact,
                    pointerInput = RaftPointerInput.Touch,
                ) {
                    Box(Modifier.width(containerWidth)) {
                        RaftBanner(
                            title = "Notice",
                            description = "A dismissible notice that must survive narrow and zero-width layout passes.",
                            status = RaftBannerStatus.Info,
                            size = bannerSize,
                            onDismiss = { dismissCount += 1 },
                            dismissLabel = "Dismiss notice",
                        )
                    }
                }
            }

            for (size in RaftBannerSize.entries) {
                bannerSize = size
                for (width in listOf(0.dp, 4.dp, 10.dp, 48.dp, 70.dp, 320.dp)) {
                    containerWidth = width
                    waitForIdle()
                }
            }

            onNodeWithContentDescription("Dismiss notice")
                .assertIsDisplayed()
                .performClick()
            waitForIdle()
            assertEquals(1, dismissCount)
        }
}
