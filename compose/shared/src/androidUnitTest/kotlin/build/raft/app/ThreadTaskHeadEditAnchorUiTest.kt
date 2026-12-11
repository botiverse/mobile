package build.raft.app

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import build.raft.app.thread.ThreadListViewport
import build.raft.app.thread.ThreadOlderMessagesListItemKey
import build.raft.app.thread.ThreadViewportOwnerTag
import build.raft.app.thread.raftThreadTaskHeadEditAnchor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * artin (Android 1.39.0, task #204): opening the task head's description editor made the page jump
 * up and down while the keyboard came in, and left the head filling the list with the messages out
 * of sight. The thread list is bottom-up (`reverseLayout`): a viewport shrinking under it keeps the
 * bottom row in place and pushes the head at the top up, frame after frame.
 *
 * Mounts a reversed LazyColumn laid out as ThreadMessagesList lays out a task conversation (the head
 * in the history boundary row, [ThreadOlderMessagesListItemKey], above the messages), rests it on
 * the head, and shrinks the list frame by frame as a keyboard does. With the head's editor open
 * ([raftThreadTaskHeadEditAnchor]) the head keeps its top on every frame; without it, or with the
 * head not resting at the top, the list keeps its bottom as before.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class ThreadTaskHeadEditAnchorUiTest {
    private val messages = List(12) { "m$it" }

    private class Harness {
        val editing = mutableStateOf(false)
        // Below the window's height (800dp less the system bars), so every change reaches the list.
        val listHeightDp = mutableStateOf(600)
        lateinit var viewport: ThreadListViewport
        lateinit var scope: CoroutineScope
        var dpPx = 1f
    }

    private fun ComposeUiTest.mount(editing: Boolean): Harness {
        val harness = Harness()
        harness.editing.value = editing
        setContent {
            harness.dpPx = with(LocalDensity.current) { 1.dp.toPx() }
            val raw = rememberLazyListState()
            val viewport = remember(raw) { ThreadListViewport(raw, reverse = true) }
            harness.viewport = viewport
            harness.scope = rememberCoroutineScope()
            LazyColumn(
                state = raw,
                reverseLayout = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(harness.listHeightDp.value.dp)
                        .raftThreadTaskHeadEditAnchor(
                            listState = viewport,
                            editing = { harness.editing.value },
                            headKey = ThreadOlderMessagesListItemKey,
                        ),
            ) {
                // Raw order of a reversed list: the newest message first (bottom), the head last (top).
                items(messages.asReversed(), key = { it }) { Box(Modifier.fillMaxWidth().height(140.dp)) }
                item(key = ThreadOlderMessagesListItemKey) { Box(Modifier.fillMaxWidth().height(360.dp)) }
            }
        }
        waitForIdle()
        // Opened at the newest message; the reader scrolls up to the head (nothing above it).
        runOnIdle { harness.scope.launch { harness.viewport.raw.scrollToItem(messages.size) } }
        waitForIdle()
        return harness
    }

    /** The head row's top from the viewport top, in px (null: not laid out). */
    private fun ComposeUiTest.headTop(harness: Harness): Int? =
        runOnIdle {
            harness.viewport.layoutInfo.visibleItemsInfo.firstOrNull { it.key == ThreadOlderMessagesListItemKey }?.offset
        }

    /** Applies [change] and lets exactly one frame lay it out. */
    private fun ComposeUiTest.oneFrame(change: () -> Unit) {
        mainClock.autoAdvance = false
        runOnIdle(change)
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    /** The keyboard comes up over [frames] frames, taking [keyboardDp] off the list. */
    private fun ComposeUiTest.keyboardUp(harness: Harness, keyboardDp: Int = 300, frames: Int = 6, eachFrame: (Int?) -> Unit = {}) {
        val start = harness.listHeightDp.value
        for (frame in 1..frames) {
            oneFrame { harness.listHeightDp.value = start - keyboardDp * frame / frames }
            eachFrame(headTop(harness))
        }
    }

    @Test
    fun theOpenEditorKeepsTheHeadStillWhileTheKeyboardComesUp() =
        runRobolectricComposeUiTest {
            val harness = mount(editing = true)
            val before = assertNotNull(headTop(harness), "head not laid out")
            assertEquals(0, before, "the head rests at the top of the list")

            keyboardUp(harness) { top -> assertEquals(before, top, "the head moved while the keyboard came up") }

            assertEquals(ThreadViewportOwnerTag.TaskHeadEditAnchor, harness.viewport.lastScrollOwnerTag)

            // The keyboard going down again: still at the top (nothing above the head to show).
            for (frame in 1..3) {
                oneFrame { harness.listHeightDp.value = 300 + 100 * frame }
                assertEquals(before, headTop(harness), "the head moved while the keyboard went down")
            }
        }

    /** The root cause, as it was: a bottom-up list keeps its bottom, so the head slides up under the bar. */
    @Test
    fun withoutAnOpenEditorTheListKeepsItsBottom() =
        runRobolectricComposeUiTest {
            val harness = mount(editing = false)
            assertEquals(0, headTop(harness))

            keyboardUp(harness)

            val keyboardPx = (300 * harness.dpPx).toInt()
            val after = assertNotNull(headTop(harness))
            assertTrue(after <= -keyboardPx + 2, "the head should have slid up by the keyboard ($keyboardPx px), at $after")
        }

    /** Scrolled into the conversation (the head not at the top): the list keeps its bottom, as before. */
    @Test
    fun aHeadScrolledPartlyAwayIsLeftAlone() =
        runRobolectricComposeUiTest {
            val harness = mount(editing = true)
            oneFrame { harness.scope.launch { harness.viewport.raw.scrollBy(-(100 * harness.dpPx)) } }
            val before = assertNotNull(headTop(harness))
            assertTrue(before < 0, "the head should be partly above the viewport, at $before")

            keyboardUp(harness, keyboardDp = 120, frames = 2)

            val after = assertNotNull(headTop(harness))
            assertTrue(after < before, "the list should have kept its bottom ($before -> $after)")
        }
}
