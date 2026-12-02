package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftForwardDestinationFilter
import build.raft.app.thread.RaftForwardDestinationFilterButton
import build.raft.app.thread.RaftForwardDestinationType
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Forward picker's Destinations filter on [build.raft.designsystem.components.RaftComboboxTagFilter]:
 * multi-select in chosen order, removable tags, responsive `+N` folding, clear ×, Lounge gating,
 * and localized search / empty / accessibility labels from [RaftDesignSystemTheme].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h720dp-xxhdpi")
class ForwardDestinationFilterUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private fun option(label: String) = hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    private val selectableRow = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    @Test
    fun pickMultipleInChosenOrderRemoveTagAndClear() =
        runRobolectricComposeUiTest {
            var filter by mutableStateOf(RaftForwardDestinationFilter())
            setContent {
                RaftDesignSystemTheme {
                    RaftForwardDestinationFilterButton(
                        filter = filter,
                        loungeAvailable = true,
                        onFilterChange = { filter = it },
                    )
                }
            }
            waitForIdle()

            // Unset: shows the "Destinations" picker trigger button.
            onNodeWithText("Destinations").performClick()
            waitForIdle()

            // Sheet opens without grabbing focus onto the search input; all 4 types are listed.
            onNode(hasSetTextAction()).assertIsNotFocused()
            onNode(option("Private chats")).assertExists()
            onNode(option("Channels")).assertExists()
            onNode(option("Threads & tasks")).assertExists()
            onNode(option("Lounges")).assertExists()

            // Picking toggles and leaves the list open, preserving the chosen order.
            onNode(option("Lounges")).performClick()
            waitForIdle()
            onNode(option("Lounges")).assertIsSelected()
            onNode(option("Private chats")).performClick()
            waitForIdle()
            onNode(option("Private chats")).assertIsSelected()
            assertEquals(
                listOf(RaftForwardDestinationType.Lounge, RaftForwardDestinationType.DirectMessage),
                filter.selectedTypes(loungeAvailable = true),
            )

            // Done closes the sheet; applied tag filter names all chosen values and exposes × controls.
            onNodeWithText("Done").performClick()
            waitForIdle()
            onAllNodes(selectableRow).assertCountEquals(0)
            onNodeWithContentDescription("Destinations: Lounges, Private chats").assertExists()
            onNodeWithContentDescription("Remove Lounges").assertExists()
            onNodeWithContentDescription("Clear Destinations").assertExists()

            // Removing the first tag leaves Private chats as the single visible tag.
            onNodeWithContentDescription("Remove Lounges").performClick()
            waitForIdle()
            assertEquals(listOf(RaftForwardDestinationType.DirectMessage), filter.selectedTypes(loungeAvailable = true))
            onNodeWithContentDescription("Destinations: Private chats").assertExists()
            onNodeWithContentDescription("Remove Private chats").assertExists()

            // Clearing returns to the unset trigger button.
            onNodeWithContentDescription("Clear Destinations").performClick()
            waitForIdle()
            assertEquals(emptyList(), filter.selectedTypes(loungeAvailable = true))
            onNodeWithText("Destinations").assertExists()
            onNodeWithContentDescription("Clear Destinations").assertDoesNotExist()
        }

    @Test
    fun loungeOmittedWhenUnavailableAndResponsiveFoldsManyTags() =
        runRobolectricComposeUiTest {
            var loungeAvailable by mutableStateOf(false)
            var filter by mutableStateOf(RaftForwardDestinationFilter(setOf(RaftForwardDestinationType.Lounge)))
            setContent {
                RaftDesignSystemTheme {
                    RaftForwardDestinationFilterButton(
                        filter = filter,
                        loungeAvailable = loungeAvailable,
                        onFilterChange = { filter = it },
                    )
                }
            }
            waitForIdle()

            // A stale Lounge choice is ignored while the Lounge is unavailable.
            onNodeWithText("Destinations").performClick()
            waitForIdle()
            onNode(option("Private chats")).assertExists()
            onNode(option("Channels")).assertExists()
            onNode(option("Threads & tasks")).assertExists()
            onNode(option("Lounges")).assertDoesNotExist()

            // Typing a non-matching query shows localized "No matches".
            onNode(hasSetTextAction()).performTextInput("zzzz")
            waitForIdle()
            onNodeWithText("No matches").assertExists()
            onNodeWithText("Done").performClick()
            waitForIdle()

            // With all 4 types active, Responsive folds overflowing tags while the trigger names all 4.
            loungeAvailable = true
            filter =
                RaftForwardDestinationFilter(
                    setOf(
                        RaftForwardDestinationType.DirectMessage,
                        RaftForwardDestinationType.Channel,
                        RaftForwardDestinationType.ThreadOrTask,
                        RaftForwardDestinationType.Lounge,
                    ),
                )
            waitForIdle()
            val removes = onAllNodesWithContentDescription("Remove ", substring = true).fetchSemanticsNodes().size
            assertTrue(removes in 1 until 4, "expected responsive folding of 4 tags, saw $removes remove buttons")
            onNodeWithContentDescription("Destinations: Private chats, Channels, Threads & tasks, Lounges").assertExists()
        }
}
