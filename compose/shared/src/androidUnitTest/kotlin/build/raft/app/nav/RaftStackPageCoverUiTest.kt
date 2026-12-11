package build.raft.app.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.thread.ThreadDeferredReplyReads
import build.raft.app.thread.rememberThreadDeferredReplyReads
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#269: a conversation that opens a reply thread over itself clears the parent's inline
 * unread badge only once the push has settled ([RaftStackPageCover]); undone mid slide, or the
 * parent closing first, it is still applied, exactly once.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftStackPageCoverUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Probe {
        var cover: RaftStackPageCover? = null
        var reads: ThreadDeferredReplyReads? = null
        var scope: CoroutineScope? = null
        val applied = mutableListOf<String>()
        val coverStateAtApply = mutableListOf<RaftStackPageCoverState?>()
    }

    @Composable
    private fun Host(stack: RaftPageStack, probe: Probe) {
        RaftMobilePageStackDisplay(stack) { page ->
            when {
                page === stack.pages.first() -> Box(Modifier.testTag(SHELL))
                page.key.pageName == PARENT -> ParentPage(probe)
                else -> Box(Modifier.testTag(REPLY))
            }
        }
    }

    @Composable
    private fun ParentPage(probe: Probe) {
        val cover = LocalRaftStackPageCover.current
        val scope = rememberCoroutineScope()
        val reads =
            rememberThreadDeferredReplyReads(key = probe) { parentMessageId, _ ->
                probe.applied += parentMessageId
                probe.coverStateAtApply += probe.cover?.state
            }
        SideEffect {
            probe.cover = cover
            probe.reads = reads
            probe.scope = scope
        }
        Box(Modifier.testTag(PARENT))
    }

    private fun openParent(stack: RaftPageStack) {
        stack.open(PARENT, JsonObject(mapOf("id" to JsonPrimitive("parent"))), from = stack.pages.last())
    }

    /** What the parent's reply chip does: push the reply thread, defer the read until it settles. */
    private fun openReply(stack: RaftPageStack, probe: Probe) {
        stack.open(REPLY, JsonObject(mapOf("id" to JsonPrimitive("reply"))), from = stack.pages.last())
        probe.reads!!.deferUntilPushSettled(probe.scope!!, probe.cover, parentMessageId = "m1", threadChannelId = "thread-1")
    }

    @Test
    fun theReadLandsOnceThePushOverTheParentSettles() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val probe = Probe()
            setContent { Host(stack, probe) }
            runOnIdle { openParent(stack) }
            waitForIdle()
            assertNotNull(probe.cover, "a non-root stack page gets its cover")
            assertEquals(RaftStackPageCoverState.OnTop, probe.cover?.state)

            mainClock.autoAdvance = false
            runOnIdle { openReply(stack, probe) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertEquals(RaftStackPageCoverState.CoveredInPush, probe.cover?.state)
                assertTrue(probe.applied.isEmpty(), "the parent changed mid slide: ${probe.applied}")
            }

            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(listOf("m1"), probe.applied)
            assertEquals(listOf<RaftStackPageCoverState?>(RaftStackPageCoverState.Covered), probe.coverStateAtApply)

            // Leaving the parent later applies nothing more.
            runOnIdle {
                stack.back()
                stack.back()
            }
            waitForIdle()
            assertEquals(listOf("m1"), probe.applied)
        }

    @Test
    fun aPushUndoneMidSlideStillAppliesTheReadOnce() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val probe = Probe()
            setContent { Host(stack, probe) }
            runOnIdle { openParent(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openReply(stack, probe) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertTrue(probe.applied.isEmpty())
                stack.back()
            }
            advanceFrames(1)
            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(listOf("m1"), probe.applied, "the reader came back before the push settled")
            assertEquals(RaftStackPageCoverState.OnTop, probe.cover?.state)

            runOnIdle { stack.back() }
            waitForIdle()
            assertEquals(listOf("m1"), probe.applied, "closing the parent afterwards applies nothing more")
        }

    @Test
    fun aParentClosedMidSlideStillAppliesTheReadOnce() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val probe = Probe()
            setContent { Host(stack, probe) }
            runOnIdle { openParent(stack) }
            waitForIdle()

            mainClock.autoAdvance = false
            runOnIdle { openReply(stack, probe) }
            advanceFrames(PushThenMidSlideFrames)
            runOnIdle {
                assertTrue(probe.applied.isEmpty())
                // Both pages go at once (a notification open, a server switch): the parent leaves.
                stack.back()
                stack.back()
            }
            advanceFrames(1)
            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(1, stack.pages.size)
            assertEquals(listOf("m1"), probe.applied)
        }

    /** Frames on a paused clock: each one sees the snapshot writes made before it. */
    private fun androidx.compose.ui.test.ComposeUiTest.advanceFrames(count: Int) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    private companion object {
        const val PushThenMidSlideFrames = 7
        const val SHELL = "shell"
        const val PARENT = "parent"
        const val REPLY = "reply"
    }
}
