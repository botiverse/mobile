package build.raft.app

import android.graphics.Rect
import android.text.Selection
import android.text.Spannable
import android.widget.TextView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextStyle
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shared.R
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageActionSheet
import build.raft.app.thread.ThreadMessageActionSheetSelectTextTag
import build.raft.app.thread.ThreadMessageActionSheetSurfaceTag
import build.raft.app.thread.ThreadMessageSheetMode
import build.raft.app.thread.threadMessageSheetDismissByDrag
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
 * dm:@artin:#225: the message sheet's Select Text page must not close on a drag down while text is
 * selected there (the drag was meant for the text or a handle, and closing throws the selection
 * away); with nothing selected a drag down closes it as before. A selection handle dragged toward
 * the bottom scrolls the text (the TextView asks its parent to bring the point into view), and the
 * sheet stays where it is.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadMessageSelectTextDragUiTest {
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

    private val longBody = (1..80).joinToString("\n") { "Line $it of a long message that overflows the sheet." }

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    /** Opens the message sheet and its Select Text page; returns a counter of [onDismiss] calls. */
    private fun ComposeUiTest.openSelectText(body: String): IntArray {
        val dismissed = intArrayOf(0)
        mainClock.autoAdvance = false
        setContent {
            val message =
                RaftThreadMessageItem(
                    id = "m1",
                    authorId = "agent-1",
                    authorName = "Lagoon",
                    seq = 1L,
                    body = body,
                    timestampLabel = "2026-12-13T06:00:00Z",
                )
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
                showDeleteAction = false,
                onDismiss = { dismissed[0]++ },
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
        onNode(hasClickAction() and hasText("Select text")).performClick()
        advance(400)
        onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()
        return dismissed
    }

    private fun ComposeUiTest.selectionView(): TextView {
        var view: TextView? = null
        runOnIdle {
            val decor = assertNotNull(ShadowDialog.getLatestDialog()?.window?.decorView, "the sheet's dialog window")
            view = decor.findViewById(R.id.thread_message_selection_text)
        }
        return assertNotNull(view, "the Select Text page's TextView")
    }

    private fun ComposeUiTest.select(start: Int, end: Int) {
        val view = selectionView()
        runOnIdle { Selection.setSelection(view.text as Spannable, start, end) }
        advance(100)
    }

    private fun ComposeUiTest.sheetTop(): Float =
        onNodeWithTag(ThreadMessageActionSheetSurfaceTag).fetchSemanticsNode().boundsInRoot.top

    private fun ComposeUiTest.textTop(): Float =
        onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

    /** A drag down from the page's head (a drawer drag area, under the grab handle) to the window's bottom. */
    private fun ComposeUiTest.dragDownFromHead() {
        onNodeWithTag(ThreadMessageActionSheetSelectTextTag).performTouchInput {
            swipeDown(startY = top + 24f, endY = bottom, durationMillis = 200)
        }
        advance(600)
    }

    /** A drag down that starts on the message text (the body's scroll, which hands overscroll to the drawer). */
    private fun ComposeUiTest.dragDownOnText() {
        onNodeWithTag(ThreadMessageActionSheetSelectTextTag).performTouchInput {
            swipeDown(startY = centerY, endY = bottom, durationMillis = 200)
        }
        advance(600)
    }

    @Test
    fun onlySelectTextWithASelectionTurnsDragToDismissOff() {
        assertFalse(threadMessageSheetDismissByDrag(ThreadMessageSheetMode.SelectText, hasSelection = true))
        assertTrue(threadMessageSheetDismissByDrag(ThreadMessageSheetMode.SelectText, hasSelection = false))
        assertTrue(threadMessageSheetDismissByDrag(ThreadMessageSheetMode.Actions, hasSelection = true))
        assertTrue(threadMessageSheetDismissByDrag(ThreadMessageSheetMode.EmojiPicker, hasSelection = true))
    }

    @Test
    fun withTextSelectedADragDownKeepsTheSheetAndTheSelection() =
        runRobolectricComposeUiTest {
            val dismissed = openSelectText("Hello from the message sheet, select part of me.")
            select(0, 5)
            onNode(hasText("5 characters selected", substring = true)).assertExists()
            val top = sheetTop()

            dragDownFromHead()
            assertEquals(0, dismissed[0], "a drag down on the head must not close the sheet while text is selected")
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()
            assertEquals(top, sheetTop(), 1f)

            dragDownOnText()
            assertEquals(0, dismissed[0], "a drag down on the text must not close the sheet while text is selected")
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()
            assertEquals(top, sheetTop(), 1f)
            runOnIdle { assertEquals("Hello", selectionView().let { it.text.substring(it.selectionStart, it.selectionEnd) }) }
        }

    @Test
    fun withNothingSelectedADragDownClosesTheSheet() =
        runRobolectricComposeUiTest {
            val dismissed = openSelectText("Hello from the message sheet, nothing selected.")
            dragDownFromHead()
            assertEquals(1, dismissed[0], "with nothing selected a drag down closes the sheet as before")
        }

    @Test
    fun clearingTheSelectionLetsADragDownCloseTheSheetAgain() =
        runRobolectricComposeUiTest {
            val dismissed = openSelectText("Hello from the message sheet, select then clear.")
            select(0, 5)
            dragDownFromHead()
            assertEquals(0, dismissed[0])
            select(0, 0)
            dragDownFromHead()
            assertEquals(1, dismissed[0], "once the selection is gone a drag down closes the sheet again")
        }

    @Test
    fun aHandleDraggedTowardTheBottomScrollsTheTextNotTheSheet() =
        runRobolectricComposeUiTest {
            val dismissed = openSelectText(longBody)
            select(0, 5)
            val sheet = sheetTop()
            val text = textTop()

            // What a selection handle does as it is dragged past the visible text: the TextView moves
            // the selection's end and, before drawing, brings that point into view
            // (TextView.onPreDraw -> bringPointIntoView -> requestRectangleOnScreen, the last only once
            // the view has focus, which the long press gave it on a device). Compose's AndroidView
            // turns the rectangle request into a bring-into-view of the sheet's scrolling body; the
            // test makes that last call itself for the text's last line.
            val view = selectionView()
            runOnIdle {
                val end = view.text.length - 1
                Selection.setSelection(view.text as Spannable, 0, end)
                val layout = assertNotNull(view.layout, "the TextView is laid out")
                val line = layout.getLineForOffset(end)
                view.requestRectangleOnScreen(Rect(0, layout.getLineTop(line), view.width, layout.getLineBottom(line)))
            }
            // Bring-into-view animates the scroll: give it time to settle.
            advance(2_000)

            assertTrue(textTop() < text - 20f, "the text scrolled up to show the handle (from $text to ${textTop()})")
            assertEquals(sheet, sheetTop(), 1f, "the sheet stays where it is")
            assertEquals(0, dismissed[0])

            // A drag down on the scrolled text scrolls it back and never moves or closes the sheet.
            dragDownOnText()
            dragDownOnText()
            assertEquals(sheet, sheetTop(), 1f)
            assertEquals(0, dismissed[0])
            onNodeWithTag(ThreadMessageActionSheetSelectTextTag).assertIsDisplayed()
        }
}
