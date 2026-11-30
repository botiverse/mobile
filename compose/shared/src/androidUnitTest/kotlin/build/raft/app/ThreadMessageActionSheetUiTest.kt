package build.raft.app

import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import build.raft.app.data.AgentContextViewMenuEntryState
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.SheetCompactMaxFraction
import build.raft.app.thread.ThreadMessageActionSheet
import build.raft.app.thread.ThreadMessageActionSheetEmojiPickerTag
import build.raft.app.thread.ThreadMessageActionSheetSelectTextTag
import build.raft.app.thread.ThreadMessageActionSheetSurfaceTag
import build.raft.app.thread.ThreadMessageActionSheetTag
import build.raft.app.thread.ThreadMessageLinkMenuItem
import build.raft.app.thread.ThreadMessageLinkMenuSection
import build.raft.app.thread.ThreadMessageSheetRowPressedKey
import build.raft.app.thread.threadMessageLinkMenuActions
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
 * - Compact detent scales to content up to 66% of the viewport (showing typical 9–10 item phone
 *   menus above the legacy 48% cutoff without clipping, keeping tiny menus compact, and capping
 *   oversized menus at 66%).
 * - Action rows show immediate touch-down press feedback on frame 0 (no 100ms scroll delay) and
 *   clear immediately when dragged past touchSlop so scrolling never sticks a highlight.
 * - Quick taps follow Material Design 3 / Apple HIG rules: fire tactile haptic feedback and
 *   execute the action immediately with 0ms post-release delay, while synchronously blocking
 *   duplicate dismiss taps and supporting in-place Select text morphs cleanly.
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
    fun compactSheetHeightScalesAboveLegacy48PercentWrapsShortMenusAndCapsAt66Percent() =
        runRobolectricComposeUiTest {
            var scenario by mutableStateOf("typical")
            var densityPxPerDp = 1f

            setContent {
                densityPxPerDp = LocalDensity.current.density
                val link =
                    if (scenario == "huge") {
                        ThreadMessageLinkMenuSection(
                            url = "https://example.com/docs/mobile-action-sheet",
                            items = threadMessageLinkMenuActions(isRaftLink = false).map { ThreadMessageLinkMenuItem(it) {} },
                        )
                    } else {
                        null
                    }
                val isShort = scenario == "short"
                val isHuge = scenario == "huge"
                val message = sampleMessage(id = "msg-$scenario")
                ThreadMessageActionSheet(
                    message = message,
                    replyMetadata = message.toThreadReplyMetadata(),
                    messageBodyTextStyle = TextStyle.Default,
                    showReplyAction = !isShort,
                    showSaveAction = !isShort,
                    showFollowAction = false,
                    showTaskStatusAction = false,
                    showConvertToTaskAction = !isShort,
                    createTaskFromMessage = true,
                    showReactionActions = !isShort,
                    showCopyLinkAction = !isShort,
                    showShareMessagesAction = !isShort,
                    showCancelAction = false,
                    showDeleteAction = false,
                    showTranslateAction = !isShort,
                    showForwardAction = !isShort,
                    showMarkThreadUnreadAction = isHuge,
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
                    onTranslate = {},
                    onForward = {},
                    onDownloadVideo = if (isHuge) ({}) else null,
                    link = link,
                    viewContextState =
                        if (isShort) {
                            AgentContextViewMenuEntryState.Hidden
                        } else {
                            AgentContextViewMenuEntryState.ShowOpen
                        },
                    reducedMotionOverride = true,
                )
            }
            waitForIdle()

            val typicalHeightDp =
                onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().size.height / densityPxPerDp
            assertTrue(
                typicalHeightDp > 844f * 0.48f,
                "typical 10-action menu must open taller than legacy 48% (${844f * 0.48f}dp), got ${typicalHeightDp}dp",
            )
            assertTrue(
                typicalHeightDp <= 844f * SheetCompactMaxFraction + 2f,
                "typical menu must stay within 66% ceiling, got ${typicalHeightDp}dp",
            )
            onNodeWithTag(ThreadMessageActionSheetTag).assertIsDisplayed()
            rowNode("Save").assertIsDisplayed()
            rowNode("Translate").assertIsDisplayed()

            runOnIdle { scenario = "short" }
            waitForIdle()
            val shortHeightDp =
                onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().size.height / densityPxPerDp
            assertTrue(
                shortHeightDp < 844f * 0.35f,
                "short 2-action menu should wrap snugly instead of filling half the screen, got ${shortHeightDp}dp",
            )
            assertTrue(
                shortHeightDp < typicalHeightDp - 150f,
                "short menu (${shortHeightDp}dp) should be substantially shorter than typical (${typicalHeightDp}dp)",
            )

            runOnIdle { scenario = "huge" }
            waitForIdle()
            val hugeHeightDp =
                onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().size.height / densityPxPerDp
            assertTrue(
                hugeHeightDp <= 844f * SheetCompactMaxFraction + 2f,
                "oversized menu must cap at 66% ceiling (${844f * SheetCompactMaxFraction}dp), got ${hugeHeightDp}dp",
            )
            assertTrue(
                hugeHeightDp >= typicalHeightDp - 1f,
                "oversized menu (${hugeHeightDp}dp) should be at least as tall as typical (${typicalHeightDp}dp)",
            )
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
                    reducedMotionOverride = false,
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
    fun quickTapFiresHapticExecutesImmediatelyWithZeroDelayAndBlocksDuplicateDismissTaps() =
        runRobolectricComposeUiTest {
            var copyClicks = 0
            var forwardClicks = 0
            val haptics = mutableListOf<HapticFeedbackType>()
            val recordingHaptic =
                object : HapticFeedback {
                    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                        haptics += hapticFeedbackType
                    }
                }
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
                        reducedMotionOverride = false,
                    )
                }
            }
            advance(300)

            // Quick tap on Copy Markdown: haptic AND action execute immediately (0ms post-release delay).
            rowNode("Copy Markdown").performClick()
            advance(16)
            assertEquals(listOf(HapticFeedbackType.TextHandleMove), haptics, "tap must fire tactile haptic tick")
            assertEquals(1, copyClicks, "dismissing action must execute immediately on release with 0ms delay")
            assertFalse(rowPressed("Copy Markdown"), "row must not stay stuck highlighted after release")

            // Rapid second tap on same row or another row before sheet unmount is synchronously ignored.
            rowNode("Copy Markdown").performClick()
            rowNode("Forward").performClick()
            advance(16)
            assertEquals(1, haptics.size, "duplicate taps after dismiss dispatch must not re-fire haptic")
            assertEquals(1, copyClicks, "action must execute strictly once")
            assertEquals(0, forwardClicks, "guarded cross-row tap must not execute")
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
                    reducedMotionOverride = false,
                )
            }
            advance(300)

            rowNode("Select text").performClick()
            advance(16)
            assertEquals(1, selectTextOpened, "in-place Select text morph must fire immediately")
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()

            // Return to Actions and verify subsequent actions remain completely unlocked.
            onNode(hasClickAction() and hasContentDescription("Back")).performClick()
            advance(300)
            onNodeWithTag(ThreadMessageActionSheetTag).assertIsDisplayed()
            rowNode("Copy Markdown").performClick()
            advance(16)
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
                    reducedMotionOverride = false,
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
                    reducedMotionOverride = false,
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
                    reducedMotionOverride = false,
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
}
