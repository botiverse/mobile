package build.raft.app

import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextStyle
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RecordingRaftHaptics
import build.raft.app.thread.ThreadMessageActionSheet
import build.raft.app.thread.ThreadMessageActionSheetEmojiPickerTag
import build.raft.app.thread.ThreadMessageActionSheetSelectTextTag
import build.raft.app.thread.ThreadMessageActionSheetSurfaceTag
import build.raft.app.thread.ThreadMessageActionSheetTag
import build.raft.app.thread.ThreadMessageSheetRowPressedKey
import build.raft.app.thread.toThreadReplyMetadata
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Robolectric Compose UI tests for `#proj-mobile:#462` ([ThreadMessageActionSheet]):
 * - It opens at its actions' own height (at most 66% of the window), a sub-page takes 82%, and
 *   Back returns to the actions' detent (web MessageActionSheet's snap points, slock #17990).
 * - Action rows show immediate touch-down press feedback on frame 0 (no 100ms scroll delay) and
 *   clear immediately when dragged past touchSlop so scrolling never sticks a highlight.
 * - A tap holds the row's press for 75ms, then runs the action (web
 *   MESSAGE_ACTION_SHEET_TAP_CONFIRM_MS); a row that puts the caret in a field runs at once;
 *   duplicate taps are ignored; in-place Select text morphs at once.
 * - Choosing an item doesn't vibrate, apart from Copy: result(true) as the copy runs
 *   (raft-design foundations/haptics, "Where Raft vibrates"); nothing goes around RaftHaptics.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadMessageActionSheetUiTest {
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

    private fun sampleMessage(id: String = "m1") =
        RaftThreadMessageItem(
            id = id,
            authorId = "agent-1",
            authorName = "Lagoon",
            seq = 1L,
            body = "Hello from the updated message action sheet.",
            timestampLabel = "2026-11-29T06:00:00Z",
        )

    private fun ComposeUiTest.rowNode(label: String) =
        onNode(hasClickAction() and hasText(label))

    private fun ComposeUiTest.rowPressed(label: String): Boolean =
        rowNode(label).fetchSemanticsNode().config.getOrNull(ThreadMessageSheetRowPressedKey) == true

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun ComposeUiTest.pressDialogBack() {
        runOnIdle {
            val window = assertNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog, "the sheet's dialog window")
            window.onBackPressedDispatcher.onBackPressed()
        }
        advance(400)
    }

    @Test
    fun opensAtTheCompactDetentAndASubPageTakesTheFullHeightThenBackReturns() =
        runRobolectricComposeUiTest {
            var densityPxPerDp = 1f
            var windowHeightDp = 0f
            mainClock.autoAdvance = false

            setContent {
                densityPxPerDp = LocalDensity.current.density
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    createTaskFromMessage = true,
                    showReactionActions = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = true,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showTranslateAction = true,
                    showForwardAction = true,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                )
            }
            advance(400)

            fun sheetHeightDp() = onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().size.height / densityPxPerDp
            runOnIdle {
                val window = assertNotNull(ShadowDialog.getLatestDialog()?.window?.decorView, "the sheet's dialog window")
                windowHeightDp = window.height / densityPxPerDp
            }

            // Opens at its actions' own height (web messageActionSheetCompactSnapPoint): this short
            // menu shows whole, under the 66% cap.
            val compact = sheetHeightDp()
            assertTrue(
                compact in windowHeightDp * 0.3f..windowHeightDp * 0.66f + 1f,
                "the sheet fits its actions under 66% of the ${windowHeightDp}dp window, got ${compact}dp",
            )
            val surfaceBottom = onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().boundsInRoot.bottom
            val lastRowBottom = onAllNodes(hasClickAction()).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
            assertTrue(lastRowBottom <= surfaceBottom + 1f, "every action row shows whole at Compact")

            // web ListRow: 46dp rows (a menu's are 36dp).
            val copy = rowNode("Copy Markdown").fetchSemanticsNode().boundsInRoot
            val selectText = rowNode("Select text").fetchSemanticsNode().boundsInRoot
            assertEquals(46f, copy.height / densityPxPerDp, 0.5f, "an action row's height")
            assertEquals(46f, (selectText.top - copy.top) / densityPxPerDp, 0.5f, "from one row to the next")

            // Select text takes the full 82% (its only detent).
            rowNode("Select text").performClick()
            advance(400)
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()
            val full = sheetHeightDp()
            assertTrue(
                full in windowHeightDp * 0.76f..windowHeightDp * 0.82f + 1f,
                "a sub-page takes 82% of the ${windowHeightDp}dp window, got ${full}dp",
            )

            // Back returns to the actions at the detent they were at.
            pressDialogBack()
            onNodeWithTag(ThreadMessageActionSheetTag).assertIsDisplayed()
            assertEquals(compact, sheetHeightDp(), 1f)
        }

    @Test
    fun actionRowShowsImmediatePressOnTouchDownAndClearsWhenDraggedPastTouchSlop() =
        runRobolectricComposeUiTest {
            var copyClicks = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = true,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = true,
                    createTaskFromMessage = true,
                    showReactionActions = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = true,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showTranslateAction = true,
                    showForwardAction = true,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = { copyClicks++ },
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                )
            }
            // Let slide-in finish.
            advance(300)

            assertFalse(rowPressed("Copy Markdown"), "row starts unpressed")

            // Touch down: immediate frame-0 highlight without waiting for Compose's 100ms scroll delay.
            rowNode("Copy Markdown").performTouchInput { down(center) }
            advance(16)
            assertTrue(rowPressed("Copy Markdown"), "touch-down must light up immediately on frame 0")

            // Drag past touchSlop: clears press highlight immediately so scrolling never leaves a row lit.
            rowNode("Copy Markdown").performTouchInput { moveBy(Offset(0f, -80f)) }
            advance(16)
            assertFalse(rowPressed("Copy Markdown"), "dragging past touchSlop must clear press highlight")

            rowNode("Copy Markdown").performTouchInput { up() }
            advance(150)
            assertEquals(0, copyClicks, "dragged gesture must not trigger action click")
        }

    @Test
    fun tapHoldsThePressFor75msThenRunsOnceAndBlocksDuplicateTaps() =
        runRobolectricComposeUiTest {
            var copyClicks = 0
            var forwardClicks = 0
            // Compose's own haptics must stay silent: the sheet buzzes only through RaftHaptics.
            val composeHaptics = mutableListOf<HapticFeedbackType>()
            val recordingHaptic =
                object : HapticFeedback {
                    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                        composeHaptics += hapticFeedbackType
                    }
                }
            val haptics = RecordingRaftHaptics()
            mainClock.autoAdvance = false

            setContent {
                CompositionLocalProvider(LocalHapticFeedback provides recordingHaptic) {
                    val message = sampleMessage()
                    ThreadMessageActionSheet(
                        message = message,
                        replyMetadata = message.toThreadReplyMetadata(),
                        messageBodyTextStyle = TextStyle.Default,
                        showReplyAction = true,
                        showSaveAction = true,
                        showFollowAction = false,
                        showTaskStatusAction = false,
                        showConvertToTaskAction = false,
                        showReactionActions = true,
                        showCopyLinkAction = true,
                        showShareMessagesAction = true,
                        showCancelAction = false,
                        showDeleteAction = false,
                        showForwardAction = true,
                        onDismiss = {},
                        onCopyLink = {},
                        onReply = {},
                        onCopy = { copyClicks++ },
                        onCopyCustomText = {},
                        onShareMessages = {},
                        onSave = {},
                        onFollowThread = {},
                        onUnfollowThread = {},
                        onReact = {},
                        onTaskStatusChange = {},
                        onConvertToTask = {},
                        onCancel = {},
                        onDelete = {},
                        onForward = { forwardClicks++ },
                        haptics = haptics,
                    )
                }
            }
            advance(300)

            // A tap on Copy Markdown holds the row's press; the action, and its buzz, wait 75ms.
            rowNode("Copy Markdown").performClick()
            advance(16)
            assertEquals(emptyList(), haptics.played, "the tap itself doesn't vibrate")
            assertEquals(0, copyClicks, "the action waits out the 75ms tap confirmation")
            assertTrue(rowPressed("Copy Markdown"), "the tapped row keeps its press while the tap is confirmed")
            advance(80)
            assertEquals(1, copyClicks, "the action runs once the tap is confirmed")
            assertEquals(listOf("result(true)"), haptics.played, "Copy buzzes result(true) as it copies")

            // Rapid second tap on same row or another row before sheet unmount is synchronously ignored.
            rowNode("Copy Markdown").performClick()
            rowNode("Forward").performClick()
            advance(100)
            assertEquals(listOf("result(true)"), haptics.played, "duplicate taps after dismiss dispatch must not buzz")
            assertEquals(emptyList(), composeHaptics, "nothing plays Compose's haptics around RaftHaptics")
            assertEquals(1, copyClicks, "action must execute strictly once")
            assertEquals(0, forwardClicks, "guarded cross-row tap must not execute")
        }

    @Test
    fun replyPutsTheCaretInAFieldSoItRunsWithinTheTap() =
        runRobolectricComposeUiTest {
            var replies = 0
            mainClock.autoAdvance = false
            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = true,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = false,
                    showCopyLinkAction = false,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = false,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = { replies++ },
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                )
            }
            advance(300)

            // web `focusesField`: the keyboard comes only with a focus made in the tap, so no wait.
            rowNode("Reply in thread").performClick()
            advance(16)
            assertEquals(1, replies, "Reply runs within the tap")
        }

    @Test
    fun inPlaceSelectTextMorphsImmediatelyWithoutLockingSheet() =
        runRobolectricComposeUiTest {
            var selectTextOpened = 0
            var copyClicks = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = false,
                    showCopyLinkAction = true,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = false,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = { copyClicks++ },
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                    onSelectTextOpened = { selectTextOpened++ },
                )
            }
            advance(300)

            rowNode("Select text").performClick()
            advance(16)
            assertEquals(1, selectTextOpened, "in-place Select text morph must fire immediately")
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()

            // Let the detent height animation settle before tapping Back on the moving header.
            advance(300)
            // Return to Actions and verify subsequent actions remain completely unlocked.
            onNode(hasClickAction() and hasContentDescription("Back")).performClick()
            advance(300)
            onNodeWithTag(ThreadMessageActionSheetTag).assertIsDisplayed()
            rowNode("Copy Markdown").performClick()
            // Past the 75ms tap confirmation.
            advance(100)
            assertEquals(1, copyClicks, "returning from Select text must leave actions unlocked")
        }

    @Test
    fun systemBackFromEmojiPickerReturnsToActionsThenSecondBackDismissesSheet() =
        runRobolectricComposeUiTest {
            var dismissed = 0
            var emojiPickerOpened = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = true,
                    showAddReactionAction = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = false,
                    onDismiss = { dismissed++ },
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                    onEmojiPickerOpened = { emojiPickerOpened++ },
                )
            }
            advance(300)

            onNode(hasClickAction() and hasContentDescription("Add reaction")).performClick()
            advance(300)
            assertEquals(1, emojiPickerOpened)
            onNodeWithTag(ThreadMessageActionSheetEmojiPickerTag).assertIsDisplayed()

            // First system Back steps back from Add reaction sub-page to the Actions menu (Hands 2f6f6b46).
            pressDialogBack()
            assertEquals(0, dismissed, "first system Back from EmojiPicker must return to Actions, not dismiss the sheet")
            onNodeWithTag(ThreadMessageActionSheetTag).assertIsDisplayed()
            onNodeWithTag(ThreadMessageActionSheetEmojiPickerTag).assertDoesNotExist()

            // Second system Back dismisses the sheet cleanly.
            pressDialogBack()
            assertEquals(1, dismissed, "second system Back from Actions must dismiss the sheet")
        }

    @Test
    fun systemBackFromSelectTextReturnsToActionsThenSecondBackDismissesSheet() =
        runRobolectricComposeUiTest {
            var dismissed = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = false,
                    showCopyLinkAction = true,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = false,
                    onDismiss = { dismissed++ },
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                )
            }
            advance(300)

            rowNode("Select text").performClick()
            advance(300)
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()

            // First system Back steps back from Select text sub-page to the Actions menu.
            pressDialogBack()
            assertEquals(0, dismissed, "first system Back from SelectText must return to Actions, not dismiss the sheet")
            onNodeWithTag(ThreadMessageActionSheetTag).assertIsDisplayed()
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertDoesNotExist()

            // Second system Back dismisses the sheet cleanly.
            pressDialogBack()
            assertEquals(1, dismissed, "second system Back from Actions must dismiss the sheet")
        }

    @Test
    fun systemBackCancelsInlineDeleteConfirmAndSubHeaderCloseStillDismisses() =
        runRobolectricComposeUiTest {
            var dismissed = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage()
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = true,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = true,
                    showAddReactionAction = true,
                    showCopyLinkAction = true,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = true,
                    onDismiss = { dismissed++ },
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = {},
                )
            }
            advance(300)

            rowNode("Delete").performClick()
            advance(200)
            rowNode("Cancel").assertIsDisplayed()

            // First system Back exits inline delete confirmation back to Actions without dismissing the sheet.
            pressDialogBack()
            assertEquals(0, dismissed)
            rowNode("Cancel").assertDoesNotExist()
            rowNode("Select text").assertIsDisplayed()

            // Entering EmojiPicker and tapping explicit Close (×) still dismisses immediately.
            onNode(hasClickAction() and hasContentDescription("Add reaction")).performClick()
            advance(300)
            onNodeWithTag(ThreadMessageActionSheetEmojiPickerTag).assertIsDisplayed()
            onNode(hasClickAction() and hasContentDescription("Close")).performClick()
            advance(300)
            assertEquals(1, dismissed, "explicit Close button in sub-page header must dismiss the sheet directly")
        }

    @Test
    fun shortFailedSendSheetExpandsCompactDetentForInlineDeleteConfirmWithoutClipping() =
        runRobolectricComposeUiTest {
            var deleted = 0
            mainClock.autoAdvance = false

            setContent {
                val message = sampleMessage(id = "local-send-short-1")
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = false,
                    showSaveAction = false,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = false,
                    showReactionActions = false,
                    showCopyLinkAction = false,
                    showShareMessagesAction = false,
                    showCancelAction = false,
                    showDeleteAction = true,
                    onDismiss = {},
                    onCopyLink = {},
                    onReply = {},
                    onCopy = {},
                    onCopyCustomText = {},
                    onShareMessages = {},
                    onSave = {},
                    onFollowThread = {},
                    onUnfollowThread = {},
                    onReact = {},
                    onTaskStatusChange = {},
                    onConvertToTask = {},
                    onCancel = {},
                    onDelete = { deleted++ },
                )
            }
            advance(300)

            val initialHeight = onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().size.height
            rowNode("Delete").performClick()
            advance(300)

            val expandedHeight = onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().size.height
            assertTrue(
                expandedHeight > initialHeight,
                "short failed-send sheet must grow its compact detent when inline delete confirm opens ($initialHeight -> $expandedHeight)",
            )
            val surfaceBounds = onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().boundsInRoot
            val cancelBounds = rowNode("Cancel").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val confirmDeleteButton = onAllNodes(hasClickAction() and hasText("Delete"))[0].assertIsDisplayed()
            val confirmDeleteBounds = confirmDeleteButton.fetchSemanticsNode().boundsInRoot
            assertTrue(cancelBounds.bottom <= surfaceBounds.bottom + 1f, "Cancel button must not be clipped")
            assertTrue(confirmDeleteBounds.bottom <= surfaceBounds.bottom + 1f, "Confirm Delete button must not be clipped")

            confirmDeleteButton.performClick()
            advance(150)
            assertEquals(1, deleted, "tapping confirm Delete must execute onDelete")
        }
}
