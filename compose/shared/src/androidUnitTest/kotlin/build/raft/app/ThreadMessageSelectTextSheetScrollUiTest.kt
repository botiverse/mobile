package build.raft.app

import android.text.Selection
import android.text.Spannable
import android.widget.TextView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shared.R
import build.raft.app.thread.ThreadMessageSelectTextSheet
import build.raft.app.thread.ThreadSelectTextModeToggleTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * #proj-mobile:#731 (Justin, iPhone Duo): in the Select Text sheet (task cards, task heads) a long
 * message's text sat in the sheet's scrolling body, so a selection handle dragged to the edge moved
 * the whole page. The body no longer scrolls: the native text view is bounded by the room the sheet
 * has left and scrolls its own text, so the handle's edge autoscroll is the platform's; the header
 * row and Copy / Quote stay put. A short message wraps as before.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadMessageSelectTextSheetScrollUiTest {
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

    private val longBody = (1..200).joinToString("\n") { "Line $it of a message longer than three screens." }

    private fun ComposeUiTest.open(body: String) {
        mainClock.autoAdvance = false
        setContent {
            ThreadMessageSelectTextSheet(
                markdown = body,
                senderName = "Lagoon",
                timeLabel = "14:53",
                textStyle = TextStyle.Default,
                onDismiss = {},
                onCopy = {},
                onQuote = {},
            )
        }
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(600)
        waitForIdle()
    }

    private fun ComposeUiTest.selectionView(): TextView {
        var view: TextView? = null
        runOnIdle {
            val decor = assertNotNull(ShadowDialog.getLatestDialog()?.window?.decorView, "the sheet's dialog window")
            view = decor.findViewById(R.id.thread_message_selection_text)
        }
        return assertNotNull(view, "the sheet's TextView")
    }

    private fun ComposeUiTest.top(tag: String): Float =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun aLongMessageScrollsInsideItsTextViewWithTheHeaderAndActionsFixed() =
        runRobolectricComposeUiTest {
            open(longBody)
            onNode(
                hasTestTag("thread_message_selection_text") and
                    hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)),
                useUnmergedTree = true,
            ).assertDoesNotExist()
            onNodeWithTag(ThreadSelectTextModeToggleTag).assertIsDisplayed()
            onNodeWithText("Copy").assertIsDisplayed()
            onNodeWithText("Quote").assertIsDisplayed()

            val view = selectionView()
            runOnIdle {
                assertTrue(raftTextViewMaxScrollY(view) > 0, "the long text overflows its bounded TextView")
                assertTrue(view.isVerticalScrollBarEnabled, "a TextView that scrolls itself shows its scrollbar")
            }
            val toggleTop = top(ThreadSelectTextModeToggleTag)
            val textTop = top("thread_message_selection_text")
            val copyTop = onNodeWithText("Copy").fetchSemanticsNode().boundsInRoot.top

            // A handle dragged to the text's bottom edge: the TextView brings the selection's end into view.
            runOnIdle {
                val end = view.text.length - 1
                Selection.setSelection(view.text as Spannable, 0, end)
                view.bringPointIntoView(end)
            }
            mainClock.advanceTimeBy(600)
            waitForIdle()

            runOnIdle { assertTrue(view.scrollY > 0, "the TextView scrolled its own text (scrollY ${view.scrollY})") }
            assertEquals(toggleTop, top(ThreadSelectTextModeToggleTag), 1f, "the header row stays put")
            assertEquals(textTop, top("thread_message_selection_text"), 1f, "the text view stays put")
            assertEquals(copyTop, onNodeWithText("Copy").fetchSemanticsNode().boundsInRoot.top, 1f, "the actions stay put")
        }

    @Test
    fun aShortMessageWrapsItsTextAsBefore() =
        runRobolectricComposeUiTest {
            open("A short message to copy a word from.")
            val view = selectionView()
            runOnIdle {
                assertEquals(0, raftTextViewMaxScrollY(view), "a short text fits its TextView")
                assertEquals(assertNotNull(view.layout).height, view.height, "the TextView wraps a short text")
            }
        }
}
