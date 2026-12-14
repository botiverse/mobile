package build.raft.designsystem

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.height
import build.raft.designsystem.components.RaftHeaderStatusTitle
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * RaftHeaderStatusTitle (#proj-mobile:#651) on the test's main clock: the status replaces the
 * title only after its delay, keeps the slot's height, is read instead of the title, and holds
 * its minimum time after it clears.
 */
@OptIn(ExperimentalTestApi::class)
class RaftHeaderStatusTitleTest {
    @Test
    fun theStatusTakesTheTitlesPlaceAfterItsDelayWithoutChangingHeight() =
        runComposeUiTest {
            var status by mutableStateOf<String?>(null)
            mainClock.autoAdvance = false
            setContent {
                RaftTheme {
                    RaftHeaderStatusTitle(
                        title = { RaftText("Home", style = RaftTheme.typography.headline, maxLines = 1) },
                        status = status,
                        modifier = Modifier.testTag("slot"),
                        showDelayMillis = 1000,
                        minVisibleMillis = 600,
                    )
                }
            }
            mainClock.advanceTimeByFrame()
            val titleHeight = onNodeWithTag("slot").getBoundsInRoot().height
            onNodeWithText("Home").assertExists()

            status = "Connecting…"
            mainClock.advanceTimeBy(800)
            onNodeWithContentDescription("Connecting…").assertDoesNotExist()
            onNodeWithText("Home").assertExists()

            mainClock.advanceTimeBy(400)
            onNodeWithContentDescription("Connecting…").assertExists()
            onNodeWithText("Home").assertDoesNotExist()
            mainClock.advanceTimeBy(300)
            assertEquals(titleHeight, onNodeWithTag("slot").getBoundsInRoot().height, "the status line keeps the title's height")

            // Cleared right away: held for the rest of its 600ms.
            status = null
            mainClock.advanceTimeBy(50)
            onNodeWithContentDescription("Connecting…").assertExists()
            mainClock.advanceTimeBy(800)
            onNodeWithContentDescription("Connecting…").assertDoesNotExist()
            onNodeWithText("Home").assertExists()
            assertEquals(titleHeight, onNodeWithTag("slot").getBoundsInRoot().height)
        }

    @Test
    fun aBriefStatusNeverShows() =
        runComposeUiTest {
            var status by mutableStateOf<String?>(null)
            mainClock.autoAdvance = false
            setContent {
                RaftTheme {
                    RaftHeaderStatusTitle(
                        title = { RaftText("Activity", style = RaftTheme.typography.headline) },
                        status = status,
                    )
                }
            }
            mainClock.advanceTimeByFrame()
            status = "Updating…"
            mainClock.advanceTimeBy(300)
            status = null
            mainClock.advanceTimeBy(1000)
            onNodeWithContentDescription("Updating…").assertDoesNotExist()
            onNodeWithText("Activity").assertExists()
        }
}
