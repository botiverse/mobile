package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidthIn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftComposerSendKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Hardware-keyboard composer Enter vs Ctrl+Enter / ⌘Enter send preference wired end-to-end into
 * [ThreadComposerContent]:
 * - In [RaftComposerSendKey.Enter] mode: Enter sends, Shift+Enter inserts a newline, no send hint.
 * - In [RaftComposerSendKey.ModEnter] mode: plain Enter inserts a newline, Ctrl+Enter sends, and
 *   the shortcut works without a toolbar hint.
 * - On touch-only mobile without a hardware keyboard (`hardwareKeyboardConnected = false`,
 *   `composerSendKeyEnabled = false`): plain Enter does not send and no send-key hint renders.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi-keysexposed-qwerty")
class ThreadComposerSendKeyUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun hardwareKeyboardEnterModeSendsOnEnterAndNotOnShiftEnter() =
        runRobolectricComposeUiTest {
            val events =
                showComposer(
                    composerSendKey = RaftComposerSendKey.Enter,
                    hardwareKeyboardConnected = true,
                    composerSendKeyEnabled = false,
                )
            val editor = onNode(hasSetTextAction())
            editor.performTextInput("hello")
            waitForIdle()

            onNodeWithTag(ThreadComposerSendKeyHintTestTag, useUnmergedTree = true).assertDoesNotExist()

            editor.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
            waitForIdle()
            assertTrue(events.none { it.first == "send" }, "Shift+Enter must not send: $events")

            editor.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(1, events.count { it.first == "send" }, "Plain Enter must send in Enter mode: $events")
        }

    @Test
    fun hardwareKeyboardModEnterModeNewlinesOnEnterSendsOnCtrlEnterWithoutHint() =
        runRobolectricComposeUiTest {
            val events =
                showComposer(
                    composerSendKey = RaftComposerSendKey.ModEnter,
                    hardwareKeyboardConnected = true,
                    composerSendKeyEnabled = false,
                )
            val editor = onNode(hasSetTextAction())
            // Empty composer hides the send hint.
            onNodeWithTag(ThreadComposerSendKeyHintTestTag, useUnmergedTree = true).assertDoesNotExist()

            editor.performTextInput("hello")
            waitForIdle()
            // The shortcut works without a visible hint.
            onNodeWithTag(ThreadComposerSendKeyHintTestTag, useUnmergedTree = true).assertDoesNotExist()

            // Plain Enter inserts a newline instead of sending.
            editor.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertTrue(events.none { it.first == "send" }, "Plain Enter must not send in ModEnter mode: $events")

            // Ctrl+Enter sends.
            editor.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
            waitForIdle()
            assertEquals(1, events.count { it.first == "send" }, "Ctrl+Enter must send in ModEnter mode: $events")
        }

    @Test
    fun touchOnlyMobileDoesNotSendOnPlainEnterWhenSoftEnterIsOff() =
        runRobolectricComposeUiTest {
            val events =
                showComposer(
                    composerSendKey = RaftComposerSendKey.Enter,
                    hardwareKeyboardConnected = false,
                    composerSendKeyEnabled = false,
                )
            val editor = onNode(hasSetTextAction())
            editor.performTextInput("hello")
            waitForIdle()

            onNodeWithTag(ThreadComposerSendKeyHintTestTag, useUnmergedTree = true).assertDoesNotExist()

            editor.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertTrue(events.none { it.first == "send" }, "Touch-only Enter with softEnterSends=false must not send: $events")
        }

    @Test
    @Config(sdk = [34], qualifiers = "w900dp-h700dp-xhdpi-keysexposed-qwerty")
    fun narrowPaneInWideWindowKeepsTouchSendWhenShortcutDoesNotFit() =
        runRobolectricComposeUiTest {
            val events = showComposer(
                composerSendKey = RaftComposerSendKey.ModEnter,
                hardwareKeyboardConnected = true,
                composerSendKeyEnabled = false,
                paneWidth = 200.dp,
            )
            onNode(hasSetTextAction()).performTextInput("send from split view")
            waitForIdle()
            onNodeWithTag(ThreadComposerSendKeyHintTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Add").assertIsDisplayed().performTouchInput { click() }
            waitForIdle()
            onNodeWithText("Expand").assertIsDisplayed()
            onNode(hasText("As task") and !hasTestTag("composer-as-task-toggle")).performTouchInput { click() }
            waitForIdle()
            assertEquals(1, events.count { it.first == "toggleAsTask" })
            onNodeWithContentDescription("As task").assertIsDisplayed()
            onNodeWithContentDescription("Send").assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
            waitForIdle()
            assertEquals(1, events.count { it.first == "send" })
        }

    @Test
    fun veryNarrowPaneKeepsAttachmentsAndTouchSend() =
        runRobolectricComposeUiTest {
            val events = showComposer(
                composerSendKey = RaftComposerSendKey.ModEnter,
                hardwareKeyboardConnected = true,
                composerSendKeyEnabled = false,
                paneWidth = 140.dp,
            )
            onNode(hasSetTextAction()).performTextInput("hello")
            waitForIdle()
            onNodeWithContentDescription("Add").assertIsDisplayed().performTouchInput { click() }
            waitForIdle()
            onNodeWithText("Attach file").assertIsDisplayed().performTouchInput { click() }
            waitForIdle()
            assertEquals(1, events.count { it.first == "attachFile" })
            onNodeWithContentDescription("Send").assertIsDisplayed().performTouchInput { click() }
            waitForIdle()
            assertEquals(1, events.count { it.first == "send" })
        }

    private fun ComposeUiTest.showComposer(
        composerSendKey: RaftComposerSendKey,
        hardwareKeyboardConnected: Boolean,
        composerSendKeyEnabled: Boolean,
        paneWidth: Dp = Dp.Infinity,
    ): List<Pair<String, String?>> {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val events = mutableListOf<Pair<String, String?>>()
        setContent {
            RaftDesignSystemTheme {
                val portal = remember { ThreadComposerSuggestionPortalState() }
                val expand = remember { ThreadComposerExpandState() }
                Box(Modifier.requiredWidthIn(max = paneWidth).fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    CompositionLocalProvider(
                        LocalThreadComposerSuggestionPortal provides portal,
                        LocalThreadComposerExpandState provides expand,
                    ) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "c1"),
                            state = ThreadComposerUiState(instanceId = "send-key-test"),
                            onEvent = { action, value, _, _ -> events += action to value },
                            onKeyboardHeightChange = {},
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            composerSendKeyEnabled = composerSendKeyEnabled,
                            attachmentPreviewEnabled = true,
                            composerSendKey = composerSendKey,
                            hardwareKeyboardConnected = hardwareKeyboardConnected,
                        )
                    }
                }
                ThreadComposerSuggestionPortalHost(portal)
            }
        }
        return events
    }
}
