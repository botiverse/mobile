package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadContextMenuSelectionCopy
import build.raft.app.thread.ThreadInPlaceSelectionBackOwner
import build.raft.app.thread.ThreadInPlaceSelectionTapDecision
import build.raft.app.thread.ThreadInPlaceSelectionTarget
import build.raft.app.thread.ThreadInPlaceSelectionToolbarKind
import build.raft.app.thread.ThreadInPlaceTextSelectionHost
import build.raft.app.thread.ThreadMessageLongPressRoute
import build.raft.app.thread.ThreadNewMessageMenuActionAvailability
import build.raft.app.thread.ThreadNewMessageMenuTool
import build.raft.app.thread.compactLabelResource
import build.raft.app.thread.threadInPlaceSelectionBackOwner
import build.raft.app.thread.threadInPlaceSelectionBarOffset
import build.raft.app.thread.threadInPlaceSelectionCopyText
import build.raft.app.thread.threadInPlaceSelectionCoversAll
import build.raft.app.thread.threadInPlaceSelectionDropsTouchSelection
import build.raft.app.thread.threadInPlaceSelectionMenuAvailability
import build.raft.app.thread.threadInPlaceSelectionPressIsPrimaryMouse
import build.raft.app.thread.threadInPlaceSelectionTapDecision
import build.raft.app.thread.threadInPlaceSelectionToolbarKind
import build.raft.app.thread.threadInPlaceSelectionVisibleAnchor
import build.raft.app.thread.threadInPlaceSelectionWidensToWholeMessage
import build.raft.app.thread.threadMessageLongPressRoute
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreadInPlaceTextSelectionTest {
    private val body =
        """
        |First paragraph.
        |
        |Second paragraph.
        |
        |Third paragraph.
        |
        |- first item
        |- second item
        |- third item
        """.trimMargin()

    // What the Markdown renderer registers with SelectionContainer: one selectable per block.
    private val renderedNodes =
        listOf(
            "First paragraph.",
            "Second paragraph.",
            "Third paragraph.",
            "first item",
            "second item",
            "third item"
        )

    private fun message(text: String = body) =
        RaftThreadMessageItem(id = "m1", authorId = "u1", authorName = "User", body = text)

    @Test
    fun partialSelectionAcrossBlocksJoinsOnlyTheSelectedSlices() {
        val selected = listOf("", "paragraph.", "Third", "", "", "")
        val copied =
            threadInPlaceSelectionCopyText(
                selectedTexts = selected,
                selectableTexts = renderedNodes,
                fullMessageText = body
            )

        assertEquals("paragraph.\nThird", copied)
        assertEquals(2, copied.lines().size)
        assertFalse(threadInPlaceSelectionCoversAll(selected, renderedNodes))
    }

    private class FakeSelection(
        override val messageId: String,
        override var hasSelection: Boolean,
    ) : ThreadInPlaceSelectionTarget {
        var cleared = 0

        override fun clear() {
            cleared++
            hasSelection = false
        }
    }

    @Test
    fun toggleOffLongPressAlwaysRoutesToTheMessageMenu() {
        assertEquals(
            ThreadMessageLongPressRoute.MessageMenu,
            threadMessageLongPressRoute(inPlaceSelectionEnabled = false, pressOnSelectableBody = true)
        )
        assertEquals(
            ThreadMessageLongPressRoute.MessageMenu,
            threadMessageLongPressRoute(inPlaceSelectionEnabled = false, pressOnSelectableBody = false)
        )
        // Toggle on: only a press on the body goes to the selection; the rest of the row keeps the menu.
        assertEquals(
            ThreadMessageLongPressRoute.InPlaceSelection,
            threadMessageLongPressRoute(inPlaceSelectionEnabled = true, pressOnSelectableBody = true)
        )
        assertEquals(
            ThreadMessageLongPressRoute.MessageMenu,
            threadMessageLongPressRoute(inPlaceSelectionEnabled = true, pressOnSelectableBody = false)
        )
    }

    @Test
    fun onlyAFingersSelectionWidensToTheWholeMessage() {
        assertTrue(
            threadInPlaceSelectionWidensToWholeMessage(startedByTouch = true, coversAll = false),
            "a long press starts on a word; the default is the whole message"
        )
        assertFalse(threadInPlaceSelectionWidensToWholeMessage(startedByTouch = true, coversAll = true))
        // artin, 2026-10-29: a mouse drag started mid-message was widened on its first move and
        // then kept extending from the message start.
        assertFalse(
            threadInPlaceSelectionWidensToWholeMessage(startedByTouch = false, coversAll = false),
            "a mouse drag or a double-clicked word stays what was picked"
        )
    }

    @Test
    fun aTapThatDismissesTheSelectionDoesNotAlsoOpenTheThread() {
        val host = ThreadInPlaceTextSelectionHost(enabled = true, copyText = {})
        val selection = FakeSelection(messageId = "m1", hasSelection = true)
        host.activate(selection)

        // DOWN on the same row outside the body: the selection is cleared at DOWN…
        val showingAtDown = host.onRowPointerDown("m1", insideBody = false)
        assertTrue(showingAtDown)
        assertEquals(1, selection.cleared)
        assertFalse(selection.hasSelection)
        // …so onTap must decide from the DOWN snapshot, not from the (now empty) selection.
        assertEquals(
            ThreadInPlaceSelectionTapDecision.DismissSelectionOnly,
            threadInPlaceSelectionTapDecision(showingAtDown)
        )

        // The next gesture starts with nothing selected and runs the row action again.
        val nextDown = host.onRowPointerDown("m1", insideBody = false)
        assertFalse(nextDown)
        assertEquals(ThreadInPlaceSelectionTapDecision.RunRowAction, threadInPlaceSelectionTapDecision(nextDown))
    }

    @Test
    fun viewportUpdatesDeferSnapshotStateWritesUntilSelectionOrToolbarIsActive() {
        val host = ThreadInPlaceTextSelectionHost(enabled = true, copyText = {})
        val initialBounds = Rect(0f, 200f, 1080f, 1600f)
        val imeBounds = Rect(0f, 200f, 1080f, 960f)
        val liveBounds = Rect(0f, 200f, 1080f, 1100f)
        val postReleaseBounds = Rect(0f, 200f, 1080f, 1500f)

        // While idle (no active selection or toolbar), updateViewport buffers only in a plain field.
        host.updateViewport(initialBounds)
        host.updateViewport(imeBounds)
        assertEquals(null, host.viewportInWindow)

        // Activating a selection immediately publishes the latest buffered viewport and tracks live changes.
        val selection = FakeSelection(messageId = "m1", hasSelection = true)
        host.activate(selection)
        assertEquals(imeBounds, host.viewportInWindow)
        host.updateViewport(liveBounds)
        assertEquals(liveBounds, host.viewportInWindow)

        // Once released, viewport updates stop mutating snapshot state again until next observation.
        host.release(selection)
        host.updateViewport(postReleaseBounds)
        assertEquals(liveBounds, host.viewportInWindow)

        // Toolbar observation (mouse selection path) also syncs immediately and tracks live changes.
        host.beginViewportObservation()
        assertEquals(postReleaseBounds, host.viewportInWindow)
        host.updateViewport(initialBounds)
        assertEquals(initialBounds, host.viewportInWindow)
        host.endViewportObservation()
        host.updateViewport(imeBounds)
        assertEquals(initialBounds, host.viewportInWindow)
    }

    @Test
    fun backClearsTheSelectionOnlyWhenNoMenuIsOpenAboveIt() {
        assertEquals(
            ThreadInPlaceSelectionBackOwner.MessageMenu,
            threadInPlaceSelectionBackOwner(hasSelection = true, messageMenuOpen = true)
        )
        assertEquals(
            ThreadInPlaceSelectionBackOwner.Selection,
            threadInPlaceSelectionBackOwner(hasSelection = true, messageMenuOpen = false)
        )
        assertEquals(
            ThreadInPlaceSelectionBackOwner.None,
            threadInPlaceSelectionBackOwner(hasSelection = false, messageMenuOpen = false)
        )
    }


    // Phone-ish window: top bar 0..200, list viewport 200..1600, composer 1600..2000.
    private val viewport = Rect(0f, 200f, 1080f, 1600f)
    private val popup = IntSize(300, 120)

    private fun offset(visibleSelection: Rect) =
        threadInPlaceSelectionBarOffset(visibleSelection, viewport, popup, gapPx = 16, edgePx = 16)

    private fun assertInsideViewport(offset: IntOffset) {
        assertTrue(offset.y >= viewport.top + 16, "bar over the top bar: $offset")
        assertTrue(offset.y + popup.height <= viewport.bottom - 16, "bar over the composer: $offset")
        assertTrue(offset.x >= viewport.left + 16 && offset.x + popup.width <= viewport.right - 16)
    }

    @Test
    fun selectAllOnAMessageTallerThanTheScreenKeepsTheBarInsideTheViewport() {
        // Body spans -3000..5000; everything selected; visible part == the whole viewport.
        val anchor =
            threadInPlaceSelectionVisibleAnchor(
                selectionInWindow = Rect(16f, -3000f, 1064f, 5000f),
                visibleBodyInWindow = Rect(16f, 200f, 1064f, 1600f),
                viewportInWindow = viewport
            )!!
        assertEquals(Rect(16f, 200f, 1064f, 1600f), anchor.visibleSelection)
        val bar = offset(anchor.visibleSelection)
        assertInsideViewport(bar)
        assertEquals(216, bar.y) // pinned to the top of the list, not the window bottom
    }

    private val messageMenu = ThreadNewMessageMenuActionAvailability()
    private val partialSelectionMenu = threadInPlaceSelectionMenuAvailability(messageMenu, coversAll = false)

    @Test
    fun partialSelectionKeepsOnlySelectAllCopyAndReply() {
        assertEquals(
            listOf(ThreadNewMessageMenuTool.SelectAll, ThreadNewMessageMenuTool.Copy, ThreadNewMessageMenuTool.Reply),
            partialSelectionMenu.primaryTools()
        )
        assertFalse(partialSelectionMenu.showsReactionRow())
        assertFalse(partialSelectionMenu.reactions)
        assertEquals(
            Res.string.thread_text_selection_select_all,
            ThreadNewMessageMenuTool.SelectAll.compactLabelResource(partialSelectionMenu)
        )
        // Whole-message tools never reach a partial selection, not even on the second row.
        val busy =
            threadInPlaceSelectionMenuAvailability(
                messageMenu.copy(copyLink = true, addReaction = true, followThread = true, convertToTask = true),
                coversAll = false
            )
        assertEquals(emptyList(), busy.secondaryTools())
        // A message that cannot be replied to keeps Copy and Select All only.
        val noReply = threadInPlaceSelectionMenuAvailability(messageMenu.copy(reply = false), coversAll = false)
        assertEquals(listOf(ThreadNewMessageMenuTool.SelectAll, ThreadNewMessageMenuTool.Copy), noReply.primaryTools())
    }

    @Test
    fun copyInTheSelectionMenuCopiesTheSelectionAndFallsBackToTheWholeMessage() {
        assertEquals(
            "paragraph.",
            threadInPlaceSelectionCopyText(listOf("", "paragraph."), renderedNodes, body, emptySelectionFallback = body)
        )
        assertEquals(body, threadInPlaceSelectionCopyText(emptyList(), renderedNodes, body, emptySelectionFallback = body))
    }

    @Test
    fun aMouseSelectionGetsTheSelectionToolbarAndAFingerSelectionTheFullMenu() {
        // Mouse: Compose never asks for its toolbar; the release shows Quote | Copy.
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.SelectionToolbar,
            threadInPlaceSelectionToolbarKind(
                pageActive = true,
                hasSelection = true,
                mouseSelectionEnded = true,
                platformToolbarRequested = false
            )
        )
        // Finger (long press): Compose's toolbar request keeps the full Compact menu.
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.MessageMenu,
            threadInPlaceSelectionToolbarKind(
                pageActive = true,
                hasSelection = true,
                mouseSelectionEnded = false,
                platformToolbarRequested = true
            )
        )
        // Mid-drag (button still down), no selection, or an inactive page: nothing.
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.None,
            threadInPlaceSelectionToolbarKind(pageActive = true, hasSelection = true, mouseSelectionEnded = false, platformToolbarRequested = false)
        )
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.None,
            threadInPlaceSelectionToolbarKind(pageActive = true, hasSelection = false, mouseSelectionEnded = true, platformToolbarRequested = true)
        )
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.None,
            threadInPlaceSelectionToolbarKind(pageActive = false, hasSelection = true, mouseSelectionEnded = true, platformToolbarRequested = false)
        )
    }

    @Test
    fun pointerOnlyModeKeepsTouchLongPressOnMessageMenuAndDefersMouseBodyPress() {
        assertEquals(
            ThreadMessageLongPressRoute.MessageMenu,
            threadMessageLongPressRoute(
                inPlaceSelectionEnabled = true,
                pressOnSelectableBody = true,
                pointerOnlySelection = true,
                fromTouch = true,
            ),
            "finger long-press on iPad with a mouse attached must still open the message action sheet",
        )
        assertEquals(
            ThreadMessageLongPressRoute.InPlaceSelection,
            threadMessageLongPressRoute(
                inPlaceSelectionEnabled = true,
                pressOnSelectableBody = true,
                pointerOnlySelection = true,
                fromTouch = false,
            ),
            "mouse press-and-hold on the body stays with pointer selection",
        )
        assertEquals(
            ThreadMessageLongPressRoute.MessageMenu,
            threadMessageLongPressRoute(
                inPlaceSelectionEnabled = true,
                pressOnSelectableBody = false,
                pointerOnlySelection = true,
                fromTouch = false,
            ),
        )
    }

    @Test
    fun pointerOnlyModeDropsTouchSelectionAndSuppressesLegacyTouchToolbar() {
        assertTrue(
            threadInPlaceSelectionDropsTouchSelection(
                linkLongPressOwnsGesture = false,
                pointerOnly = true,
                startedByTouch = true,
            ),
        )
        assertFalse(
            threadInPlaceSelectionDropsTouchSelection(
                linkLongPressOwnsGesture = false,
                pointerOnly = true,
                startedByTouch = false,
            ),
        )
        assertFalse(
            threadInPlaceSelectionDropsTouchSelection(
                linkLongPressOwnsGesture = false,
                pointerOnly = false,
                startedByTouch = true,
            ),
        )
        assertTrue(
            threadInPlaceSelectionDropsTouchSelection(
                linkLongPressOwnsGesture = true,
                pointerOnly = false,
                startedByTouch = true,
            ),
        )
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.SelectionToolbar,
            threadInPlaceSelectionToolbarKind(
                pageActive = true,
                hasSelection = true,
                mouseSelectionEnded = true,
                platformToolbarRequested = false,
                pointerOnly = true,
            ),
        )
        assertEquals(
            ThreadInPlaceSelectionToolbarKind.None,
            threadInPlaceSelectionToolbarKind(
                pageActive = true,
                hasSelection = true,
                mouseSelectionEnded = false,
                platformToolbarRequested = true,
                pointerOnly = true,
            ),
            "pointer-only mode never shows the retired Compact touch selection menu",
        )
        assertTrue(threadInPlaceSelectionPressIsPrimaryMouse(listOf(PointerType.Mouse), primaryPressed = true))
        assertFalse(threadInPlaceSelectionPressIsPrimaryMouse(listOf(PointerType.Touch), primaryPressed = true))
        assertFalse(threadInPlaceSelectionPressIsPrimaryMouse(listOf(PointerType.Mouse), primaryPressed = false))
    }

    @Test
    fun pointerOnlyHostDynamicToggleClearsSelectionAndPreservesViewport() {
        val host = ThreadInPlaceTextSelectionHost(enabled = false, copyText = {}, pointerOnly = true)
        val viewportBounds = Rect(0f, 120f, 1024f, 700f)

        // Viewport captured while touch-only stays buffered until a pointer attaches and activates.
        host.updateViewport(viewportBounds)
        assertFalse(host.enabled)
        assertEquals(null, host.viewportInWindow)

        host.setEnabled(true)
        assertTrue(host.enabled)

        val selection = FakeSelection(messageId = "m1", hasSelection = true)
        host.activate(selection)
        assertEquals(viewportBounds, host.viewportInWindow)

        // In pointer-only mode, a finger tap even inside the selected body clears the mouse selection.
        assertTrue(host.onRowPointerDown("m1", insideBody = true, fromTouch = true))
        assertEquals(1, selection.cleared)
        assertFalse(selection.hasSelection)

        // Disconnecting the mouse/trackpad clears any active selection and right-click copy snapshot.
        val activeSelection = FakeSelection(messageId = "m2", hasSelection = true)
        host.activate(activeSelection)
        host.contextMenuSelectionCopy =
            ThreadContextMenuSelectionCopy(
                messageId = "m2",
                anchor = RaftPopoverAnchor.forRootOffset(Offset(10f, 20f)),
                text = "selected",
            )
        host.setEnabled(false)
        assertFalse(host.enabled)
        assertEquals(1, activeSelection.cleared)
        assertFalse(activeSelection.hasSelection)
        assertEquals(null, host.contextMenuSelectionCopy)
    }
}
