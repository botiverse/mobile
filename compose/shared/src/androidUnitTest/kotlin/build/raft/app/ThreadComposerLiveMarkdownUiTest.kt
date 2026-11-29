package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftComposerSendKey
import build.raft.app.shell.raftWindowWidth
import build.raft.app.thread.ThreadComposerDock
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h720dp-xhdpi-keysexposed-qwerty")
@OptIn(ExperimentalTestApi::class)
class ThreadComposerLiveMarkdownUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun flagOffStaysInactiveEvenWhenExpandedOnFinePointer() =
        runRobolectricComposeUiTest {
            showComposer(flagEnabled = false, finePointer = true)
            onNodeWithContentDescription("Expand").performClick()
            waitForIdle()
            onNodeWithTag(ThreadComposerExpandedSurfaceTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadComposerLiveMarkdownActiveTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun touchHostStaysInactiveEvenWhenFlagOnAndExpanded() =
        runRobolectricComposeUiTest {
            showComposer(flagEnabled = true, finePointer = false)
            onNodeWithContentDescription("Expand").performClick()
            waitForIdle()
            onNodeWithTag(ThreadComposerExpandedSurfaceTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadComposerLiveMarkdownActiveTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun flagOnExpandedFinePointerActivatesLiveMarkdownAndPreservesExactSourceBytes() =
        runRobolectricComposeUiTest {
            val events = showComposer(flagEnabled = true, finePointer = true)
            val editor = onNode(hasSetTextAction())
            // Collapsed: live Markdown stays off.
            onNodeWithTag(ThreadComposerLiveMarkdownActiveTestTag, useUnmergedTree = true).assertDoesNotExist()

            // Expand: live Markdown activates.
            onNodeWithContentDescription("Expand").performClick()
            waitForIdle()
            onNodeWithTag(ThreadComposerLiveMarkdownActiveTestTag, useUnmergedTree = true).assertExists()

            // Typing Markdown keeps exact byte-for-byte source in change events.
            editor.performTextInput("a **bold** word")
            waitForIdle()
            assertEquals("a **bold** word", events.lastOrNull { it.first == "change" }?.second)
            editor.assertIsFocused()

            // Format bar bulleted list still writes plain Markdown into the source buffer.
            onNodeWithContentDescription("Bulleted list").assertExists().performClick()
            waitForIdle()
            assertEquals("- a **bold** word", events.lastOrNull { it.first == "change" }?.second)

            // Collapse: live Markdown deactivates cleanly.
            onNodeWithTag(ThreadComposerCollapseButtonTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(ThreadComposerLiveMarkdownActiveTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    private fun ComposeUiTest.showComposer(
        flagEnabled: Boolean,
        finePointer: Boolean,
    ): List<Pair<String, String?>> {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val events = mutableListOf<Pair<String, String?>>()
        setContent {
            val portal = remember { ThreadComposerSuggestionPortalState() }
            val expandState = remember { ThreadComposerExpandState() }
            val surface = remember { ThreadComposerSurface(channelId = "chan-live-md") }
            val expanded =
                expandState.isExpanded(
                    conversationKey = surface.expandConversationKey,
                    canExpand = threadComposerCanExpand(expandable = true, windowWidthDp = raftWindowWidth()),
                )
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    LocalThreadComposerSuggestionPortal provides portal,
                    LocalThreadComposerExpandState provides expandState,
                    LocalThreadComposerLiveMarkdownEnabled provides flagEnabled,
                    LocalThreadComposerLiveMarkdownFinePointerOverride provides finePointer,
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Box(
                            modifier =
                                if (expanded) {
                                    Modifier.fillMaxWidth().height(ThreadComposerExpandedMessageListStripHeight)
                                } else {
                                    Modifier.fillMaxWidth().weight(1f)
                                },
                        )
                        ThreadComposerDock(
                            modifier = if (expanded) Modifier.weight(1f) else Modifier,
                            expanded = expanded,
                        ) {
                            ThreadComposerContent(
                                surface = surface,
                                state = ThreadComposerUiState(instanceId = "live-md-ui-test"),
                                onEvent = { action, value, _, _ -> events += action to value },
                                onKeyboardHeightChange = {},
                                contentPaddingTop = 0.dp,
                                contentPaddingBottom = 0.dp,
                                composerSendKeyEnabled = true,
                                composerSendKey = RaftComposerSendKey.Enter,
                                hardwareKeyboardConnected = true,
                                attachmentPreviewEnabled = true,
                            )
                        }
                    }
                }
                ThreadComposerSuggestionPortalHost(portal)
            }
        }
        waitForIdle()
        return events
    }
}
