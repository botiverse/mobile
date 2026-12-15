package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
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
import build.raft.app.thread.ThreadComposerDock
import build.raft.designsystem.components.LocalRaftPaneGridSizes
import build.raft.designsystem.components.RAFT_PANE_GRID_COLUMN_TEST_TAG
import build.raft.designsystem.components.RAFT_PANE_GRID_MAIN_TEST_TAG
import build.raft.designsystem.components.RaftPaneGrid
import build.raft.designsystem.components.RaftPaneGridCell
import build.raft.designsystem.components.RaftPaneGridColumn
import build.raft.designsystem.components.RaftPaneGridColumnBounds
import build.raft.designsystem.components.RaftPaneGridMemorySizes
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

    @Test
    @Config(sdk = [34], qualifiers = "w1032dp-h700dp-xhdpi-keysexposed-qwerty")
    fun clippedMainPaneInRaftPaneGridKeepsSendInsideVisibleBoundsAndClickable() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val events = mutableListOf<Pair<String, String?>>()
            val artifact = RaftPaneGridColumnBounds(id = "artifact", defaultWidthDp = 480f, minWidthDp = 480f)
            val details = RaftPaneGridColumnBounds(id = "details", defaultWidthDp = 234f, minWidthDp = 234f)
            setContent {
                RaftDesignSystemTheme {
                    val sizes = remember { RaftPaneGridMemorySizes() }
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    val expand = remember { ThreadComposerExpandState() }
                    CompositionLocalProvider(LocalRaftPaneGridSizes provides sizes) {
                        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(1032.dp, 700.dp)) {
                            RaftPaneGrid(
                                columns = listOf(
                                    RaftPaneGridColumn(artifact, "Resize", listOf(RaftPaneGridCell("artifact") { Box(Modifier.fillMaxSize()) })),
                                    RaftPaneGridColumn(details, "Resize", listOf(RaftPaneGridCell("details") { Box(Modifier.fillMaxSize()) })),
                                ),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                Column(Modifier.fillMaxSize()) {
                                    Spacer(Modifier.weight(1f))
                                    ThreadComposerDock {
                                        CompositionLocalProvider(
                                            LocalThreadComposerSuggestionPortal provides portal,
                                            LocalThreadComposerExpandState provides expand,
                                        ) {
                                            ThreadComposerContent(
                                                surface = ThreadComposerSurface(channelId = "c1"),
                                                state = ThreadComposerUiState(instanceId = "clipped-main-pane"),
                                                onEvent = { action, value, _, _ -> events += action to value },
                                                onKeyboardHeightChange = {},
                                                contentPaddingTop = 0.dp,
                                                contentPaddingBottom = 0.dp,
                                                composerSendKeyEnabled = false,
                                                attachmentPreviewEnabled = true,
                                                composerSendKey = RaftComposerSendKey.ModEnter,
                                                hardwareKeyboardConnected = true,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ThreadComposerSuggestionPortalHost(portal)
                }
            }
            waitForIdle()
            onNode(hasSetTextAction()).performTextInput("hello clipped main")
            waitForIdle()

            val mainNode = onNodeWithTag(RAFT_PANE_GRID_MAIN_TEST_TAG, useUnmergedTree = true).fetchSemanticsNode()
            val mainLeft = mainNode.positionInRoot.x
            val mainRight = mainLeft + mainNode.size.width
            assertTrue(mainNode.size.width < 360f * RuntimeEnvironment.getApplication().resources.displayMetrics.density,
                "Test requires a clipped main pane narrower than 360dp, got ${mainNode.size.width}px")
            val sendInteraction = onNode(hasContentDescription("Send") and hasAnyAncestor(hasTestTag(RAFT_PANE_GRID_MAIN_TEST_TAG)))
            sendInteraction.assertIsDisplayed().assertIsEnabled()
            val sendSemantics = sendInteraction.fetchSemanticsNode()
            val sendLeft = sendSemantics.positionInRoot.x
            val sendRight = sendLeft + sendSemantics.size.width
            assertTrue(sendLeft >= mainLeft - 1f && sendRight <= mainRight + 1f,
                "Send must be laid out inside clipped main pane ($mainLeft..$mainRight), got $sendLeft..$sendRight")
            sendInteraction.performTouchInput { click() }
            waitForIdle()
            assertEquals(1, events.count { it.first == "send" }, "Clicking Send inside clipped main pane must send")
        }

    @Test
    @Config(sdk = [34], qualifiers = "w1032dp-h700dp-xhdpi-keysexposed-qwerty")
    fun clippedSideThreadColumnInRaftPaneGridKeepsSendInsideVisibleBoundsAndClickable() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val events = mutableListOf<Pair<String, String?>>()
            val thread = RaftPaneGridColumnBounds(id = "thread", defaultWidthDp = 360f, minWidthDp = 360f)
            val artifact = RaftPaneGridColumnBounds(id = "artifact", defaultWidthDp = 480f, minWidthDp = 480f)
            setContent {
                RaftDesignSystemTheme {
                    val sizes = remember { RaftPaneGridMemorySizes().apply { setWidth(thread, 260f) } }
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    val expand = remember { ThreadComposerExpandState() }
                    CompositionLocalProvider(LocalRaftPaneGridSizes provides sizes) {
                        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(1032.dp, 700.dp)) {
                            RaftPaneGrid(
                                columns = listOf(
                                    RaftPaneGridColumn(
                                        bounds = thread,
                                        resizeLabel = "Resize",
                                        cells = listOf(
                                            RaftPaneGridCell("thread") {
                                                // Mirror ThreadRouteScaffold's nested empty RaftPaneGrid inside a side column.
                                                RaftPaneGrid(columns = emptyList(), modifier = Modifier.fillMaxSize()) {
                                                    Column(Modifier.fillMaxSize()) {
                                                        Spacer(Modifier.weight(1f))
                                                        ThreadComposerDock {
                                                            CompositionLocalProvider(
                                                                LocalThreadComposerSuggestionPortal provides portal,
                                                                LocalThreadComposerExpandState provides expand,
                                                            ) {
                                                                ThreadComposerContent(
                                                                    surface = ThreadComposerSurface(
                                                                        channelId = "c1-thread",
                                                                        parentChannelId = "c1",
                                                                        parentMessageId = "m1",
                                                                        showTaskButton = false,
                                                                    ),
                                                                    state = ThreadComposerUiState(instanceId = "clipped-thread-pane"),
                                                                    onEvent = { action, value, _, _ -> events += action to value },
                                                                    onKeyboardHeightChange = {},
                                                                    contentPaddingTop = 0.dp,
                                                                    contentPaddingBottom = 0.dp,
                                                                    composerSendKeyEnabled = false,
                                                                    attachmentPreviewEnabled = true,
                                                                    composerSendKey = RaftComposerSendKey.ModEnter,
                                                                    hardwareKeyboardConnected = true,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            },
                                        ),
                                    ),
                                    RaftPaneGridColumn(artifact, "Resize", listOf(RaftPaneGridCell("artifact") { Box(Modifier.fillMaxSize()) })),
                                ),
                                modifier = Modifier.fillMaxSize(),
                            ) { Box(Modifier.fillMaxSize()) }
                        }
                    }
                    ThreadComposerSuggestionPortalHost(portal)
                }
            }
            waitForIdle()
            onNode(hasSetTextAction()).performTextInput("hello clipped thread")
            waitForIdle()

            val colTag = RAFT_PANE_GRID_COLUMN_TEST_TAG + "thread"
            val colNode = onNodeWithTag(colTag, useUnmergedTree = true).fetchSemanticsNode()
            val colLeft = colNode.positionInRoot.x
            val colRight = colLeft + colNode.size.width
            assertTrue(colNode.size.width < 360f * RuntimeEnvironment.getApplication().resources.displayMetrics.density,
                "Test requires a clipped thread column narrower than 360dp, got ${colNode.size.width}px")
            val sendInteraction = onNode(hasContentDescription("Send") and hasAnyAncestor(hasTestTag(colTag)))
            sendInteraction.assertIsDisplayed().assertIsEnabled()
            val sendSemantics = sendInteraction.fetchSemanticsNode()
            val sendLeft = sendSemantics.positionInRoot.x
            val sendRight = sendLeft + sendSemantics.size.width
            assertTrue(sendLeft >= colLeft - 1f && sendRight <= colRight + 1f,
                "Send must be laid out inside clipped thread column ($colLeft..$colRight), got $sendLeft..$sendRight")
            sendInteraction.performTouchInput { click() }
            waitForIdle()
            assertEquals(1, events.count { it.first == "send" }, "Clicking Send inside clipped thread column must send")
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
